#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Turns a soak.py run directory into plots (png) and report.md: memory/thread/fd slopes, wakeups, network,
# reconnects, keepalive intervals in idle, message delivery, crashes. Test tool, not shipped.
#   python3 analyze.py <run dir>
import csv, os, re, sys
from datetime import datetime

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

d = sys.argv[1]
# Rows where adb failed (pid not a number: the emulator hung or died) carry no process data: dropped.
rows = [r for r in csv.DictReader(open(os.path.join(d, "samples.csv"))) if r["pid"].isdigit()]
events = list(csv.DictReader(open(os.path.join(d, "events.csv"))))
fl = open(os.path.join(d, "fl.log"), errors="replace").read().splitlines()


def col(name, cast=float):
    out = []
    for r in rows:
        try: out.append(cast(r[name]))
        except (ValueError, KeyError): out.append(np.nan)
    return np.array(out)


t0 = datetime.fromisoformat(events[0]["ts"])
h = np.array([(datetime.fromisoformat(r["ts"]) - t0).total_seconds() / 3600 for r in rows])
hours = h[-1] if len(h) else 0


def slope(y, start_h=1.0):
    """Least-squares slope per hour, skipping the first hour (warm-up: caches, JIT, first icons)."""
    m = (h >= start_h) & ~np.isnan(y)
    if m.sum() < 3: m = ~np.isnan(y)
    if m.sum() < 2: return float("nan")
    return float(np.polyfit(h[m], y[m], 1)[0])


# Phases from the event log, for shading.
spans, cur, cur_t = [], None, 0.0
for e in events:
    t = (datetime.fromisoformat(e["ts"]) - t0).total_seconds() / 3600
    if e["phase"] != cur:
        if cur is not None: spans.append((cur, cur_t, t))
        cur, cur_t = e["phase"], t
spans.append((cur, cur_t, max(hours, cur_t)))
SHADE = {"idle": "#dde8f5", "night": "#c5d3e8", "glance": "#f5ecd5"}


def shade(ax):
    for ph, a, b in spans:
        if ph in SHADE: ax.axvspan(a, b, color=SHADE[ph], lw=0)


def fig(name, series, ylabel, title):
    f, ax = plt.subplots(figsize=(10, 4)); shade(ax)
    for label, y in series: ax.plot(h, y, marker=".", label=label)
    ax.set_xlabel("hours"); ax.set_ylabel(ylabel); ax.set_title(title); ax.grid(alpha=.3); ax.legend(loc="upper left")
    f.tight_layout(); f.savefig(os.path.join(d, name), dpi=110); plt.close(f)


pss, java, native = col("pss_kb") / 1024, col("java_kb") / 1024, col("native_kb") / 1024
thr, fds = col("threads"), col("fds")
fig("memory.png", [("PSS", pss), ("Java heap", java), ("Native heap", native)], "MB", "Launcher process memory (shaded: screen off)")
fig("threads_fds.png", [("threads", thr), ("fds", fds)], "count", "Threads and file descriptors")
wua, wl, jobs = col("wakeup_alarms"), col("wakelock_count"), col("jobs")
fig("wakeups.png", [("wakeup alarms", wua), ("wakelock acquisitions", wl), ("jobs", jobs)], "cumulative", "Battery: cumulative counts since reset")
net = (col("net_rx") + col("net_tx")) / 1e6
fig("network.png", [("rx+tx", net)], "MB cumulative", "Network bytes for the uid (batterystats)")

# Keepalive: intervals between phone pings at FakeLaptop, coloured by the policy in force.
ping_t, pol_t, pol_v = [], [], []
day = t0.date()
def fl_time(line):
    m = re.match(r"(\d\d):(\d\d):(\d\d) ", line)
    if not m: return None
    t = datetime.combine(day, datetime.min.time()).replace(hour=int(m[1]), minute=int(m[2]), second=int(m[3]))
    return (t - t0).total_seconds() / 3600
last, offset = None, 0.0
for line in fl:
    t = fl_time(line)
    if t is None: continue
    if last is not None and t + offset < last - 1: offset += 24  # past midnight
    t += offset; last = t
    if '<-  {"t":"ping"' in line: ping_t.append(t)
    m = re.search(r"POLICY .* keepalive_s=(\d+)", line)
    if m: pol_t.append(t); pol_v.append(int(m[1]))
ping_t = np.array(ping_t)
iv = np.diff(ping_t) * 3600 if len(ping_t) > 1 else np.array([])
f, ax = plt.subplots(figsize=(10, 4)); shade(ax)
if len(iv): ax.scatter(ping_t[1:], iv, s=6, label="ping interval at laptop (s)")
if pol_t: ax.step(pol_t, pol_v, where="post", color="C3", label="link.policy keepalive_s")
ax.set_yscale("log"); ax.set_xlabel("hours"); ax.set_ylabel("s"); ax.legend(loc="upper left"); ax.grid(alpha=.3)
ax.set_title("Keepalive (shaded: screen off)"); f.tight_layout(); f.savefig(os.path.join(d, "keepalive.png"), dpi=110); plt.close(f)

# Idle keepalive check: in idle/night spans, time-weighted share with policy 240 and median ping gap.
def policy_at(t):
    v = None
    for pt, pv in zip(pol_t, pol_v):
        if pt <= t: v = pv
        else: break
    return v
idle_iv = [x for t, x in zip(ping_t[1:], iv) if any(ph in ("idle", "night") and a + 0.05 < t <= b for ph, a, b in spans)]
idle_pol = [policy_at(t) for t in ping_t[1:] if any(ph in ("idle", "night") and a + 0.05 < t <= b for ph, a, b in spans)]
share240 = (sum(1 for v in idle_pol if v == 240) / len(idle_pol)) if idle_pol else float("nan")

# Reconnects: TLS sessions at FakeLaptop; the driver's own FakeLaptop restarts and Wi-Fi offs explain some.
tls = sum(1 for l in fl if "TLS ok" in l)
fl_restarts = sum(1 for e in events if e["event"] == "fl_start") - 1
wifi_offs = sum(1 for e in events if e["event"] == "wifi" and e["detail"] == "off")
# Storms: >3 TLS sessions within any 2 minutes.
tls_t = []
last, offset = None, 0.0
for line in fl:
    t = fl_time(line)
    if t is None: continue
    if last is not None and t + offset < last - 1: offset += 24
    t += offset; last = t
    if "TLS ok" in line: tls_t.append(t)
storms = sum(1 for i in range(len(tls_t)) if sum(1 for x in tls_t[i:] if x - tls_t[i] < 2 / 60) > 3)

# CPU while the screen is off: deltas between consecutive samples taken with the screen off in idle/night.
cpu = col("cpu_user_ms") + col("cpu_sys_ms")
scr = col("screen")
off_ms = off_h = 0.0
for i in range(1, len(rows)):
    if scr[i] == 0 and scr[i - 1] == 0 and rows[i]["phase"] in ("idle", "night") and cpu[i] >= cpu[i - 1]:
        off_ms += cpu[i] - cpu[i - 1]; off_h += h[i] - h[i - 1]
cpu_off_s_per_h = off_ms / 1000 / off_h if off_h else float("nan")
cpu_all_s_per_h = (cpu[-1] - cpu[0]) / 1000 / (h[-1] - h[0]) if len(h) > 1 else float("nan")

# Network from netstats (batterystats' per-uid counters on the emulator stay near zero): netstats.txt is
# `dumpsys netstats detail` taken after `dumpsys netstats --poll` at the end of the run.
net_netstats = float("nan")
ns = os.path.join(d, "netstats.txt")
if os.path.exists(ns):
    uid = open(os.path.join(d, "uid.txt")).read().strip() if os.path.exists(os.path.join(d, "uid.txt")) else None
    start_epoch = t0.timestamp() - 7200  # buckets are 2 h; the first bucket may start before the run
    tot, take = 0, False
    for line in open(ns):
        if "ident=" in line:
            take = uid is not None and f"uid={uid} " in line and "tag=0x0" in line
        elif take:
            m = re.search(r"st=(\d+) rb=(\d+) rp=\d+ tb=(\d+)", line)
            if m and int(m[1]) >= start_epoch: tot += int(m[2]) + int(m[3])
    net_netstats = tot / 1e6

last = rows[-1] if rows else {}
def num(k):
    try: return float(last.get(k, "nan"))
    except ValueError: return float("nan")
notif_posted, notif_rx = num("notif_posted"), num("fl_notif_rx")
sms_sent, sms_rx = num("sms_sent"), num("fl_sms_rx")
pids = [r["pid"] for r in rows if r["pid"]]
# problems.txt has every process's lines: keep only the launcher's pids.
own = set(pids)
own_problems = []
pp = os.path.join(d, "problems.txt")
if os.path.exists(pp):
    for l in open(pp, errors="replace"):
        f = l.split()
        if len(f) > 3 and (f[2] in own or "ANR in dev.nullsect0r" in l or "Process: dev.nullsect0r" in l): own_problems.append(l.rstrip())
own_strict = sum(1 for l in own_problems if "StrictMode" in l)
per_h = lambda v: v / hours if hours else float("nan")

rep = f"""# eDEX Link soak report

Run: `{d}`; {hours:.2f} h, {len(rows)} samples, {len(events)} events. Emulator (API 35 google_apis x86_64), battery
unplugged via dumpsys, Doze forced/stepped by the driver, so wakeups are those the app *requests*; the emulator
CPU never really suspends.

## Key numbers
| metric | value |
|---|---|
| PSS start → end | {pss[0]:.1f} → {pss[-1]:.1f} MB (slope after 1 h: {slope(pss):+.2f} MB/h) |
| Java heap slope | {slope(java):+.2f} MB/h; native heap slope {slope(native):+.2f} MB/h |
| threads start → end (min/max) | {thr[0]:.0f} → {thr[-1]:.0f} ({np.nanmin(thr):.0f}/{np.nanmax(thr):.0f}), slope {slope(thr):+.2f}/h |
| fds start → end (min/max) | {fds[0]:.0f} → {fds[-1]:.0f} ({np.nanmin(fds):.0f}/{np.nanmax(fds):.0f}), slope {slope(fds):+.2f}/h |
| wakeup alarms | {wua[-1]:.0f} total, {per_h(wua[-1]):.1f}/h |
| wakelock acquisitions | {wl[-1]:.0f} total, {per_h(wl[-1]):.1f}/h, held {col('wakelock_ms')[-1]/1000:.0f} s |
| jobs | {jobs[-1]:.0f} total, {per_h(jobs[-1]):.1f}/h |
| network (uid) | {net[-1]:.2f} MB, {per_h(net[-1]) * 24:.1f} MB/day extrapolated |
| CPU (uid) | {(col('cpu_user_ms')[-1] + col('cpu_sys_ms')[-1]) / 1000:.0f} s total; {cpu_all_s_per_h:.0f} s/h overall, {cpu_off_s_per_h:.1f} s/h with the screen off ({off_h:.1f} h) |
| network (netstats, uid, all interfaces) | {net_netstats:.2f} MB, {per_h(net_netstats) * 24:.1f} MB/day extrapolated |
| TLS sessions at laptop | {tls} ({per_h(tls):.1f}/h); driver caused {fl_restarts} laptop restarts + {wifi_offs} Wi-Fi offs |
| reconnect storms (>3 sessions in 2 min) | {storms} |
| keepalive in idle/night | policy 240 s for {share240 * 100:.0f}% of idle pings; median idle ping gap {np.median(idle_iv) if idle_iv else float('nan'):.0f} s ({len(idle_iv)} gaps) |
| policy changes | {len(pol_v)} |
| notifications posted → at laptop | {notif_posted:.0f} → {notif_rx:.0f} (dropped by design while offline) |
| SMS sent → at laptop | {sms_sent:.0f} → {sms_rx:.0f} |
| laptop seq sent / max phone ack | {num('fl_seq_sent'):.0f} / {num('fl_max_ack'):.0f} |
| crashes / ANRs / StrictMode lines (launcher pids) | {num('logcat_crash'):.0f} / {num('logcat_anr'):.0f} / {own_strict} ({len(own_problems)} problem lines from the launcher) |
| process pids seen | {len(set(pids))} ({', '.join(sorted(set(pids)))}) |

![memory](memory.png)
![threads](threads_fds.png)
![wakeups](wakeups.png)
![network](network.png)
![keepalive](keepalive.png)
"""
open(os.path.join(d, "report.md"), "w").write(rep)
print(rep)
