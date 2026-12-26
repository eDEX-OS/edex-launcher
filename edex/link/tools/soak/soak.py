#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Soak driver for eDEX Link + launcher on an emulator: approximates a day of real use and samples the process.
# Test tool, not shipped. Needs an emulator with the debug build installed, set as Home and paired with a
# FakeLaptop that this script runs itself (same laptop.p12 + ./state, so restarts keep the identity).
#
#   python3 soak.py --serial emulator-5660 --hours 8 --fl-dir /tmp/fl-soak --port 47866 --out <dir>
#
# Run it detached (systemd-run --user, or setsid nohup); everything is written incrementally under --out:
#   events.csv   ts,elapsed_s,phase,event,detail
#   samples.csv  one row every --sample-min minutes (memory, threads, fds, batterystats, FakeLaptop counters)
#   fl.log       FakeLaptop output (appended across restarts)   logcat.txt  adb logcat (all buffers)
#   threads-<n>.txt thread-name histogram per sample (leak diagnosis)
# analyze.py turns that into plots and a report.
import argparse, csv, os, random, re, signal, subprocess, sys, time

p = argparse.ArgumentParser()
p.add_argument("--serial", default="emulator-5660")
p.add_argument("--pkg", default="dev.nullsect0r.edexlauncher.debug")
p.add_argument("--hours", type=float, default=8)
p.add_argument("--fl-dir", default="/tmp/fl-soak")
p.add_argument("--port", type=int, default=47866)
p.add_argument("--out", required=True)
p.add_argument("--sample-min", type=float, default=10)
p.add_argument("--fl-restart-min", type=float, default=45)
p.add_argument("--seed", type=int, default=1)
p.add_argument("--no-reset", action="store_true", help="don't reset batterystats (resuming a run)")
a = p.parse_args()

ADB = [os.path.expanduser("~/Android/Sdk/platform-tools/adb"), "-s", a.serial]
os.makedirs(a.out, exist_ok=True)
rnd = random.Random(a.seed)
T0 = time.time()
phase = "start"


def now():
    return time.strftime("%Y-%m-%dT%H:%M:%S")


def sh(cmd, timeout=60):
    try:
        r = subprocess.run(ADB + ["shell", cmd], capture_output=True, text=True, timeout=timeout)
        return r.stdout
    except Exception as e:
        return f"ERR {e}"


def adb(*args, timeout=60):
    try:
        return subprocess.run(ADB + list(args), capture_output=True, text=True, timeout=timeout).stdout
    except Exception as e:
        return f"ERR {e}"


ev_f = open(os.path.join(a.out, "events.csv"), "a", newline="")
ev = csv.writer(ev_f)
if ev_f.tell() == 0:
    ev.writerow(["ts", "elapsed_s", "phase", "event", "detail"])


def event(name, detail=""):
    ev.writerow([now(), int(time.time() - T0), phase, name, detail])
    ev_f.flush()


# ---------------------------------------------------------------- FakeLaptop
fl_proc = None
fl_log = open(os.path.join(a.out, "fl.log"), "a")


def fl_start():
    global fl_proc
    fl_proc = subprocess.Popen(["java", f"-Dport={a.port}", "FakeLaptop.java"], cwd=a.fl_dir,
                               stdout=fl_log, stderr=subprocess.STDOUT, start_new_session=True)
    event("fl_start", f"pid={fl_proc.pid}")


def fl_stop():
    global fl_proc
    if fl_proc and fl_proc.poll() is None:
        fl_proc.kill()
        fl_proc.wait(timeout=20)
        event("fl_kill", f"pid={fl_proc.pid}")
    fl_proc = None


def fl_cmd(line):
    with open(os.path.join(a.fl_dir, "cmd"), "a") as f:
        f.write(line + "\n")
    event("fl_cmd", line)


# ---------------------------------------------------------------- logcat
logcat_proc = None


def logcat_ensure():
    global logcat_proc
    if logcat_proc is None or logcat_proc.poll() is not None:
        logcat_proc = subprocess.Popen(ADB + ["logcat", "-b", "all", "-v", "threadtime", "-T", "1"],
                                       stdout=open(os.path.join(a.out, "logcat.txt"), "a"),
                                       stderr=subprocess.DEVNULL, start_new_session=True)


# ---------------------------------------------------------------- device actions
counters = {"notif_posted": 0, "sms_sent": 0, "clip_sent": 0, "ring": 0, "media": 0, "file": 0, "wifi_off": 0}
screen_on = True


def screen(on):
    global screen_on
    if on:
        sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
    else:
        sh("input keyevent KEYCODE_SLEEP")
    screen_on = on
    event("screen", "on" if on else "off")


def doze(kind):
    if kind == "deep":
        sh("dumpsys deviceidle force-idle deep")
    elif kind == "light":
        sh("dumpsys deviceidle force-idle light")
    elif kind == "step_deep":
        kind += ":" + sh("dumpsys deviceidle step deep").strip().replace("\n", " ")
    elif kind == "step_light":
        kind += ":" + sh("dumpsys deviceidle step light").strip().replace("\n", " ")
    elif kind == "unforce":
        sh("dumpsys deviceidle unforce")
    event("doze", kind)


def wifi(on):
    sh("svc wifi " + ("enable" if on else "disable"))
    if not on:
        counters["wifi_off"] += 1
    event("wifi", "on" if on else "off")


def notif():
    counters["notif_posted"] += 1
    n = counters["notif_posted"]
    sh(f"su 2000 cmd notification post -S bigtext -t 'soak{n}' soak{n % 7} 'soak body {n}'")
    event("notif_post", f"soak{n}")


def sms():
    counters["sms_sent"] += 1
    n = counters["sms_sent"]
    adb("emu", "sms", "send", f"555010{n % 5}", f"soak sms {n}")
    event("sms", f"soak sms {n}")


def laptop_traffic():
    k = rnd.choice(["clip", "clip", "ring", "media", "file", "status"])
    if k == "clip":
        counters["clip_sent"] += 1
        fl_cmd(f"clip soakclip{counters['clip_sent']}")
    elif k == "ring":
        counters["ring"] += 1
        fl_cmd("ring true"); time.sleep(4); fl_cmd("ring false")
    elif k == "media":
        counters["media"] += 1
        fl_cmd(rnd.choice(["media", "mediaseek", "mediapause"]))
        time.sleep(3)
        if rnd.random() < 0.5:
            fl_cmd("mediaoff")
    elif k == "file":
        counters["file"] += 1
        path = os.path.join(a.fl_dir, f"soakfile{counters['file'] % 4}.bin")
        if not os.path.exists(path):
            with open(path, "wb") as f:
                f.write(os.urandom(rnd.choice([2_000, 40_000, 300_000, 1_200_000])))
        fl_cmd("file " + path)
    else:
        fl_cmd(f"laptop {rnd.randint(20, 100)} {rnd.choice(['true', 'false'])}")


APPS = ["com.android.settings", "com.google.android.contacts", "com.google.android.deskclock", "com.google.android.dialer",
        "com.android.chrome", "com.google.android.calendar"]


def app_switch():
    pkg = rnd.choice(APPS)
    sh(f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
    event("app", pkg)
    time.sleep(rnd.uniform(5, 25))
    sh("input swipe 540 1600 540 600 200")
    time.sleep(2)
    sh("input keyevent KEYCODE_HOME")
    event("app", "home")


def bucket():
    b = rnd.choice(["active", "working_set", "frequent", "rare", "restricted"])
    sh(f"am set-standby-bucket {a.pkg} {b}")
    event("bucket", b + " -> " + sh(f"am get-standby-bucket {a.pkg}").strip())


# ---------------------------------------------------------------- sampling
S_COLS = ["ts", "elapsed_s", "phase", "screen", "pid", "pss_kb", "java_kb", "native_kb", "graphics_kb", "threads",
          "fds", "wakeup_alarms", "alarms", "wakelock_count", "wakelock_ms", "jobs", "job_ms", "net_rx", "net_tx",
          "cpu_user_ms", "cpu_sys_ms", "fl_tls", "fl_closed", "fl_pings", "fl_policy", "fl_last_keepalive",
          "fl_notif_rx", "fl_sms_rx", "fl_seq_sent", "fl_max_ack", "logcat_crash", "logcat_anr", "logcat_strict",
          "bucket", "idle_state"] + list(counters)
s_f = open(os.path.join(a.out, "samples.csv"), "a", newline="")
sw = csv.writer(s_f)
if s_f.tell() == 0:
    sw.writerow(S_COLS)
sample_n = 0


def kb(text, label):
    m = re.search(r"^\s*" + re.escape(label) + r":\s+(\d+)", text, re.M)
    return int(m.group(1)) if m else ""


def batterystats(uid):
    out = sh("dumpsys batterystats --checkin", timeout=120)
    r = dict(wakeup_alarms=0, alarms=0, wakelock_count=0, wakelock_ms=0, jobs=0, job_ms=0, net_rx=0, net_tx=0,
             cpu_user_ms=0, cpu_sys_ms=0)
    for line in out.splitlines():
        f = line.split(",")
        if len(f) < 5 or f[1] != str(uid) or f[2] != "l":
            continue
        t = f[3]
        try:
            if t == "wua":  # wakeup alarm: name, count
                r["wakeup_alarms"] += int(f[-1])
            elif t == "wl":  # name, full ms, f, count, cur, max, total, p, partial ms, count, cur, max, total, bp, ...
                i = f.index("p", 5)
                r["wakelock_ms"] += int(f[i + 1]); r["wakelock_count"] += int(f[i + 2])
            elif t == "jb":  # name, ms, count
                r["job_ms"] += int(f[5]); r["jobs"] += int(f[6])
            elif t == "nt":  # mobile rx, mobile tx, wifi rx, wifi tx, ...
                r["net_rx"] += int(f[4]) + int(f[6]); r["net_tx"] += int(f[5]) + int(f[7])
            elif t == "cpu":
                r["cpu_user_ms"] += int(f[4]); r["cpu_sys_ms"] += int(f[5])
        except (IndexError, ValueError):
            pass
    am = sh(f"dumpsys alarm | grep -A3 ' {a.pkg}$' | head -20")
    m = re.search(r"(\d+) alarms", am)
    if m:
        r["alarms"] = int(m.group(1))
    return r


def fl_counters():
    try:
        txt = open(os.path.join(a.out, "fl.log"), errors="replace").read()
    except OSError:
        txt = ""
    pol = re.findall(r"POLICY .* keepalive_s=(\d+)", txt)
    sent = [int(x) for x in re.findall(r'  -> \{"t":"[a-z.]+","seq":(\d+)', txt)]
    acks = [int(x) for x in re.findall(r'<-  \{"t":"[a-z.]+"(?:,"seq":\d+)?,"ack":(\d+)', txt)]
    return dict(fl_tls=txt.count("TLS ok"), fl_closed=txt.count("link closed") + txt.count("link error"),
                fl_pings=len(re.findall(r'<-  \{"t":"ping"', txt)), fl_policy=len(pol),
                fl_last_keepalive=pol[-1] if pol else "",
                fl_notif_rx=len(set(re.findall(r'"t":"notif.posted".*?"title":"(soak\d+)"', txt))),
                fl_sms_rx=len(set(re.findall(r'"t":"text\.[a-z.]+".*?(soak sms \d+)', txt))),
                fl_seq_sent=max(sent) if sent else 0, fl_max_ack=max(acks) if acks else 0)


_lc = {"off": 0, "crash": 0, "anr": 0, "strict": 0}


def logcat_counts():
    """Incremental: only the part of logcat.txt added since the last sample is scanned."""
    try:
        with open(os.path.join(a.out, "logcat.txt"), errors="replace") as f:
            f.seek(_lc["off"]); txt = f.read(); _lc["off"] = f.tell()
    except OSError:
        txt = ""
    pk = re.escape(a.pkg)
    crashes = re.findall(r"AndroidRuntime: Process: " + pk + r"\b", txt) + re.findall(r"Fatal signal.*\(" + pk[:15], txt)
    with open(os.path.join(a.out, "problems.txt"), "a") as out:
        for l in txt.splitlines():
            if re.search(r"FATAL EXCEPTION|ANR in|StrictMode|Fatal signal|EdexLink.*(uncaught|runtime start|outbox: dropped)", l):
                out.write(l + "\n")
    _lc["crash"] += len(crashes)
    _lc["anr"] += len(re.findall(r"ANR in " + pk, txt))
    _lc["strict"] += len(re.findall(r"StrictMode", txt))
    return _lc["crash"], _lc["anr"], _lc["strict"]


def sample():
    global sample_n
    sample_n += 1
    pid = sh(f"pidof {a.pkg}").strip().split(" ")[0]
    mem = sh(f"dumpsys meminfo {a.pkg}", timeout=120)
    threads = fds = ""
    if pid:
        st = sh(f"cat /proc/{pid}/status")
        m = re.search(r"Threads:\s+(\d+)", st)
        threads = int(m.group(1)) if m else ""
        fds = sh(f"ls /proc/{pid}/fd | wc -l").strip()
        names = sh(f"cat /proc/{pid}/task/*/comm | sort | uniq -c | sort -rn")
        with open(os.path.join(a.out, f"threads-{sample_n:03d}.txt"), "w") as f:
            f.write(names)
        fdl = sh(f"ls -l /proc/{pid}/fd | sed 's/.*-> //' | sed 's/[0-9]\\+/N/g' | sort | uniq -c | sort -rn")
        with open(os.path.join(a.out, f"fds-{sample_n:03d}.txt"), "w") as f:
            f.write(fdl)
    uid = re.search(r"(?:userId|appId)=(\d+)", sh(f"dumpsys package {a.pkg} | grep -E 'userId=|appId=' | head -1"))
    bs = batterystats(uid.group(1)) if uid else {}
    crash, anr, strict = logcat_counts()
    row = dict(ts=now(), elapsed_s=int(time.time() - T0), phase=phase, screen=int(screen_on), pid=pid,
               pss_kb=kb(mem, "TOTAL PSS") or kb(mem, "TOTAL"), java_kb=kb(mem, "Java Heap"),
               native_kb=kb(mem, "Native Heap"), graphics_kb=kb(mem, "Graphics"), threads=threads, fds=fds,
               logcat_crash=crash, logcat_anr=anr, logcat_strict=strict,
               bucket=sh(f"am get-standby-bucket {a.pkg}").strip(),
               idle_state=sh("dumpsys deviceidle get deep").strip() + "/" + sh("dumpsys deviceidle get light").strip(),
               **bs, **fl_counters(), **counters)
    sw.writerow([row.get(c, "") for c in S_COLS])
    s_f.flush()


# ---------------------------------------------------------------- the day
def stop(*_):
    event("stop", "signal")
    fl_stop()
    if logcat_proc:
        logcat_proc.kill()
    sys.exit(0)


signal.signal(signal.SIGTERM, stop)
signal.signal(signal.SIGINT, stop)

adb("root"); time.sleep(3); adb("wait-for-device")
sh(f"cmd notification allow_listener {a.pkg}/de.mm20.launcher2.notifications.NotificationService")
if not a.no_reset:
    sh("dumpsys batterystats --reset")
sh("dumpsys battery unplug")
sh("settings put global stay_on_while_plugged_in 0")
event("start", f"hours={a.hours} seed={a.seed}")
logcat_ensure()
fl_start()
time.sleep(20)

end = T0 + a.hours * 3600
next_sample = time.time()
next_fl_restart = time.time() + a.fl_restart_min * 60 * rnd.uniform(0.9, 1.1)


def housekeeping():
    """Sampling, FakeLaptop restarts and logcat upkeep; called between every action."""
    global next_sample, next_fl_restart
    logcat_ensure()
    if fl_proc is None or fl_proc.poll() is not None:
        event("fl_died", str(fl_proc.returncode if fl_proc else None)); fl_start()
    if time.time() >= next_fl_restart:
        fl_stop(); time.sleep(rnd.uniform(5, 90)); fl_start()
        next_fl_restart = time.time() + a.fl_restart_min * 60 * rnd.uniform(0.85, 1.15)
    if time.time() >= next_sample:
        sample(); next_sample += a.sample_min * 60


def wait(seconds):
    t_end = time.time() + seconds
    while time.time() < t_end:
        housekeeping()
        time.sleep(min(15, max(0, t_end - time.time())))


def active_phase():
    """Phone in hand: screen on, app switching, notifications and laptop traffic."""
    global phase
    phase = "active"
    doze("unforce"); screen(True)
    t_end = time.time() + rnd.uniform(4, 15) * 60
    while time.time() < t_end:
        r = rnd.random()
        if r < 0.30: app_switch()
        elif r < 0.50: laptop_traffic()
        elif r < 0.65: notif()
        elif r < 0.72: sms()
        elif r < 0.77: wifi(False); wait(rnd.uniform(3, 20)); wifi(True)
        elif r < 0.80: bucket()
        wait(rnd.uniform(20, 90))


def pocket_phase():
    """Screen off in a pocket: light then deep Doze with maintenance windows; sparse incoming traffic."""
    global phase
    phase = "idle"
    screen(False)
    wait(rnd.uniform(60, 300))
    deep = rnd.random() < 0.6
    if deep:
        for _ in range(rnd.randint(2, 6)):
            doze("step_deep"); wait(rnd.uniform(20, 90))
    else:
        for _ in range(rnd.randint(1, 4)):
            doze("step_light"); wait(rnd.uniform(20, 90))
    t_end = time.time() + rnd.uniform(15, 50) * 60
    while time.time() < t_end:
        r = rnd.random()
        if r < 0.25: notif()
        elif r < 0.35: sms()
        elif r < 0.50: laptop_traffic()
        elif r < 0.55: wifi(False); wait(rnd.uniform(30, 240)); wifi(True)
        elif r < 0.60: bucket()
        elif r < 0.65: doze("deep" if deep else "light")
        wait(rnd.uniform(120, 600))
    # Glance at the phone: a short screen-on with no traffic, then back in the pocket some of the time.
    if rnd.random() < 0.4:
        phase = "glance"; screen(True); wait(rnd.uniform(10, 60)); screen(False)


def night_phase():
    """A long quiet stretch (screen off, forced deep idle, almost no traffic): keepalive should sit at 240 s."""
    global phase
    phase = "night"
    screen(False); wait(60); doze("deep")
    t_end = time.time() + rnd.uniform(45, 75) * 60
    while time.time() < t_end:
        if rnd.random() < 0.15: notif()
        wait(rnd.uniform(600, 1200))
    doze("unforce")


try:
    n = 0
    while time.time() < end:
        n += 1
        active_phase()
        if time.time() >= end: break
        if n % 4 == 0: night_phase()
        else: pocket_phase()
    phase = "end"
    screen(True); wait(120); sample()
    event("end", "done")
finally:
    fl_stop()
    if logcat_proc:
        logcat_proc.kill()
