// SPDX-License-Identifier: AGPL-3.0-or-later
// Test tool, not shipped. Make laptop.p12 with keytool (EC secp256r1, alias laptop, storepass changeit), then:
//   java [-Ddrop=20000] [-Dport=47820] [-Drelay=wss://…] [-Dbt=AA:BB:…|auto] [-Dpsm=N] FakeLaptop.java   (prints the pairing URI; the emulator reaches it at 10.0.2.2)
//   -Dbt/-Dpsm: the Bluetooth side (tools/bt_fake_laptop.py tunnels BT links to this port): `bt=` in the URI and
//   link.candidates. The pair id is written to ./pair_id on pairing and deleted on unpair (bt_fake_laptop.py
//   advertises only while it exists). Like edex-linkd, lan stays the active link while it is up; bt is standby.
//   Commands, one per line, appended to ./cmd: clip <text> | ring true/false | dismiss <key> |
//   action <key> <id> [text] | media | mediaseek | mediapause | mediaoff | file <path> | slow <ms> | cancel |
//   dropat <bytes> | drop | threads | messages <thread> | read <thread> | sms <number> <text> | fileget <ref> |
//   laptop <battery|null> <charging> |
//   p2preq (link.p2p.request hotspot) | p2poffer <host> [ssid pass [freq]] (link.p2p.offer p2p; prints the answer time) | p2pclose | p2pcand <host> (candidates
//   with a p2p list) | revoke (pair.revoke) | mctl <id> <action> [pos] (media.control to the phone).
//   lastRx/nextSeq persist in ./state (like edex-linkd's SQLite), so a restart resumes the session. Lines are timestamped.
//   Prints POLICY lines for every link.policy (v1.2 adaptive keepalive).
// Minimal eDEX Link v1 laptop for testing the phone side (TLS server, pairing, hello, acks, link.use).
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.regex.*;

public class FakeLaptop {
    static String CODE = "7k3mq9xw2p";
    static int PORT = Integer.getInteger("port", 47820);
    static String DEVICE_ID = "0123456789abcdef0123456789abcdef";
    static String session = "11112222333344445555666677778888";
    static long lastRx = 0, nextSeq = 1;
    static String laptopFp;
    static synchronized void saveState() { try (FileWriter w = new FileWriter("state")) { w.write(lastRx + " " + nextSeq); } catch (IOException e) {} }
    static volatile String phoneFp;
    static int dropAfterMs = Integer.getInteger("drop", 0);
    static volatile OutputStream activeOut;
    static volatile Socket activeSock;
    static volatile String activeKind;
    /** -Dbt=auto: the address/PSM bt_fake_laptop.py wrote to ./bt_addr and ./bt_psm. */
    static String btAddr() { String v = System.getProperty("bt"); return "auto".equals(v) ? readTrim("bt_addr") : v; }
    static int btPsm() { if ("auto".equals(System.getProperty("bt"))) try { return Integer.parseInt(readTrim("bt_psm")); } catch (Exception e) { return 0; } return Integer.getInteger("psm", 0); }
    static String readTrim(String f) { try { return new String(java.nio.file.Files.readAllBytes(new File(f).toPath())).trim(); } catch (IOException e) { return null; } }
    /** Authenticated links by kind (after hello): {out, socket}. lan is preferred as the active link. */
    static final Map<String, Object[]> links = new LinkedHashMap<>();
    static synchronized void useLink(String kind) throws IOException {
        Object[] l = links.get(kind); if (l == null) return;
        activeOut = (OutputStream) l[0]; activeSock = (Socket) l[1]; activeKind = kind;
        send(activeOut, "{\"t\":\"link.use\",\"b\":{\"link\":\"" + kind + "\"}}");
        System.out.println("ACTIVE " + kind + " (links " + links.keySet() + ")");
    }
    static Map<String, String[]> offers = new HashMap<>(); // xfer_id -> {name,size,sha}
    static Map<String, Long> received = new HashMap<>();
    static File outFile; static String outId; static long dropAt = -1; static long phoneHas = -1;
    static volatile long p2pOfferAt = 0; static volatile long slowMs = 0; static volatile String cancelled;

    static String b64(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    static byte[] sha(byte[]... parts) throws Exception { MessageDigest d = MessageDigest.getInstance("SHA-256"); for (byte[] p : parts) d.update(p); return d.digest(); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }

    public static void main(String[] a) throws Exception {
        PrintStream raw = System.out;
        System.setOut(new PrintStream(raw, true) { @Override public void println(String x) { super.println(java.time.LocalTime.now().withNano(0) + " " + x); } });
        try { String[] st = new String(java.nio.file.Files.readAllBytes(new File("state").toPath())).trim().split(" "); lastRx = Long.parseLong(st[0]); nextSeq = Long.parseLong(st[1]); System.out.println("state lastRx=" + lastRx + " nextSeq=" + nextSeq); } catch (Exception e) {}
        KeyStore ks = KeyStore.getInstance("PKCS12"); ks.load(new FileInputStream("laptop.p12"), "changeit".toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate("laptop");
        laptopFp = b64(sha(cert.getPublicKey().getEncoded()));
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509"); kmf.init(ks, "changeit".toCharArray());
        TrustManager trustAll = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String t) throws CertificateException {
                try { phoneFp = b64(sha(c[0].getPublicKey().getEncoded())); } catch (Exception e) { throw new CertificateException(e); }
            }
            public void checkServerTrusted(X509Certificate[] c, String t) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3"); ctx.init(kmf.getKeyManagers(), new TrustManager[]{trustAll}, null);
        SSLServerSocket ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(PORT);
        SSLParameters p = ss.getSSLParameters(); p.setProtocols(new String[]{"TLSv1.3"}); p.setNeedClientAuth(true);
        p.setApplicationProtocols(new String[]{"edexlink/1"}); ss.setSSLParameters(p);
        String uri = "edexlink://pair?v=1&id=" + DEVICE_ID + "&n=Fake%20laptop&fp=" + laptopFp + "&c=" + CODE + "&p=" + PORT + "&h=10.0.2.2"
            + (System.getProperty("relay") != null ? "&r=" + URLEncoder.encode(System.getProperty("relay"), "UTF-8") : "")
            + (btAddr() != null ? "&bt=" + URLEncoder.encode(btAddr(), "UTF-8") : "");
        System.out.println("URI " + uri); System.out.flush();
        new Thread(FakeLaptop::commands).start();
        while (true) { Socket s = ss.accept(); new Thread(() -> handle((SSLSocket) s)).start(); }
    }

    static void send(OutputStream o, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        synchronized (o) { DataOutputStream d = new DataOutputStream(o); d.writeInt(b.length + 1); d.writeByte(0x4A); d.write(b); d.flush(); }
        System.out.println("  -> " + json);
    }
    static void reliable(String t, String body) throws IOException {
        if (activeOut == null) { System.out.println("no link"); return; }
        long seq = nextSeq++; saveState();
        try { send(activeOut, "{\"t\":\"" + t + "\",\"seq\":" + seq + ",\"ack\":" + lastRx + ",\"b\":" + body + "}"); }
        catch (IOException e) { nextSeq = seq; saveState(); activeOut = null; throw e; } // no outbox here: keep seq contiguous
    }
    static void binary(OutputStream o, String header, byte[] data, int off, int len) throws IOException {
        byte[] h = header.getBytes(StandardCharsets.UTF_8);
        synchronized (o) { DataOutputStream d = new DataOutputStream(o); d.writeInt(1 + 4 + h.length + len); d.writeByte(0x42); d.writeInt(h.length); d.write(h); d.write(data, off, len); d.flush(); }
    }
    /** Commands from /tmp/fakelaptop/cmd (one per line, file is cleared after reading). */
    static void commands() {
        File f = new File("cmd");
        while (true) {
            try {
                Thread.sleep(700);
                if (!f.exists() || f.length() == 0) continue;
                List<String> lines = java.nio.file.Files.readAllLines(f.toPath()); new FileWriter(f).close();
                for (String l : lines) {
                    String[] a = l.trim().split(" ", 2); if (a[0].isEmpty()) continue;
                    System.out.println("CMD " + l);
                    switch (a[0]) {
                        case "clip": reliable("clip.set", "{\"text\":\"" + a[1] + "\",\"time\":1}"); break;
                        case "ring": reliable("find.ring", "{\"on\":" + a[1] + "}"); break;
                        case "dismiss": reliable("notif.dismiss", "{\"key\":\"" + a[1] + "\"}"); break;
                        case "action": { String[] r = a[1].split(" ", 3); reliable("notif.action", "{\"key\":\"" + r[0] + "\",\"action\":\"" + r[1] + "\",\"text\":" + (r.length > 2 ? "\"" + r[2] + "\"" : "null") + "}"); break; }
                        case "media": reliable("media.state", "{\"sessions\":[{\"id\":\"spotify\",\"app\":\"Spotify\",\"title\":\"Laptop song\",\"artist\":\"Artist\",\"album\":\"\",\"playing\":true,\"position_ms\":0,\"duration_ms\":1000,\"can\":[\"play\",\"pause\",\"next\",\"prev\"]}]}"); break;
                        case "file": {
                            outFile = new File(a[1]); outId = String.format("%032x", new java.math.BigInteger(1, sha(String.valueOf(System.nanoTime()).getBytes())).shiftRight(128));
                            byte[] all = java.nio.file.Files.readAllBytes(outFile.toPath());
                            reliable("file.offer", "{\"xfer_id\":\"" + outId + "\",\"name\":\"" + outFile.getName() + "\",\"size\":" + all.length + ",\"mime\":\"application/octet-stream\",\"sha256\":\"" + hex(sha(all)) + "\",\"mtime\":1}");
                            break;
                        }
                        case "mediaseek": reliable("media.state", "{\"sessions\":[{\"id\":\"mpv\",\"app\":\"mpv\",\"title\":\"Laptop film\",\"artist\":\"Director\",\"album\":\"\",\"playing\":true,\"position_ms\":60000,\"duration_ms\":5400000,\"can\":[\"play\",\"pause\",\"next\",\"prev\",\"seek\"]}]}"); break;
                        case "mediapause": reliable("media.state", "{\"sessions\":[{\"id\":\"mpv\",\"app\":\"mpv\",\"title\":\"Laptop film\",\"artist\":\"Director\",\"album\":\"\",\"playing\":false,\"position_ms\":61000,\"duration_ms\":5400000,\"can\":[\"play\",\"pause\",\"next\",\"prev\",\"seek\"]}]}"); break;
                        case "mediaoff": reliable("media.state", "{\"sessions\":[]}"); break;
                        case "slow": slowMs = Long.parseLong(a[1]); break;
                        case "cancel": reliable("file.cancel", "{\"xfer_id\":\"" + outId + "\"}"); cancelled = outId; break;
                        case "threads": reliable("text.threads.get", "{\"before\":null,\"limit\":20}"); break;
                        case "messages": reliable("text.messages.get", "{\"thread\":\"" + a[1] + "\",\"before\":null,\"limit\":20}"); break;
                        case "read": reliable("text.read", "{\"thread\":\"" + a[1] + "\"}"); break;
                        case "sms": { String[] r = a[1].split(" ", 2); reliable("text.send", "{\"client_id\":\"c" + System.currentTimeMillis() + "\",\"addresses\":[\"" + r[0] + "\"],\"body\":\"" + r[1] + "\",\"attachments\":[]}"); break; }
                        case "fileget": reliable("file.get", "{\"xfer_id\":\"" + String.format("%032x", System.nanoTime()) + "\",\"ref\":\"" + a[1] + "\"}"); break;
                        case "laptop": { String[] r = a[1].split(" "); reliable("status.laptop", "{\"battery\":" + r[0] + ",\"charging\":" + (r.length > 1 ? r[1] : "false") + ",\"locked\":false}"); break; }
                        case "dropat": dropAt = Long.parseLong(a[1]); break;
                        case "drop": if (activeSock != null) activeSock.close(); break;
                        case "p2preq": send(activeOut, "{\"t\":\"link.p2p.request\",\"b\":{\"mode\":\"hotspot\"}}"); break;
                        case "p2poffer": { String[] r = a[1].split(" "); // <host> [ssid passphrase [freq]] (defaults: tools/p2ppeer's group)
                            p2pOfferAt = System.currentTimeMillis();
                            send(activeOut, "{\"t\":\"link.p2p.offer\",\"b\":{\"mode\":\"p2p\",\"ssid\":\"" + (r.length > 1 ? r[1] : "DIRECT-fk-eDEX") + "\",\"passphrase\":\"" + (r.length > 2 ? r[2] : "fakepass123") + "\",\"freq\":" + (r.length > 3 ? r[3] : "2437") + ",\"host\":\"" + r[0] + "\",\"port\":" + PORT + "}}"); break; }
                        case "p2pclose": send(activeOut, "{\"t\":\"link.p2p.close\",\"b\":{}}"); break;
                        case "p2pcand": send(activeOut, "{\"t\":\"link.candidates\",\"b\":{\"lan\":[{\"host\":\"10.0.2.2\",\"port\":" + PORT + "}],\"p2p\":[{\"host\":\"" + a[1] + "\",\"port\":" + PORT + "}]}}"); break;
                        case "mctl": { String[] r = a[1].split(" "); reliable("media.control", "{\"id\":\"" + r[0] + "\",\"action\":\"" + r[1] + "\",\"position_ms\":" + (r.length > 2 ? r[2] : "null") + "}"); break; }
                        case "revoke": reliable("pair.revoke", "{}"); new File("pair_id").delete(); break;
                    }
                }
            } catch (Exception e) { System.out.println("cmd error: " + e); }
        }
    }
    static void sendFileFrom(OutputStream out, long offset) {
        new Thread(() -> { try {
            byte[] all = java.nio.file.Files.readAllBytes(outFile.toPath());
            long off = offset; String id = outId;
            while (off < all.length) {
                if (id.equals(cancelled)) { System.out.println("file send stopped (cancelled) at " + off); return; }
                if (slowMs > 0) Thread.sleep(slowMs);
                int n = (int) Math.min("bt".equals(activeKind) ? 16384 : slowMs > 0 ? 65536 : 262144, all.length - off); // §6.2: 16 KiB on bt
                binary(out, "{\"xfer_id\":\"" + outId + "\",\"offset\":" + off + "}", all, (int) off, n);
                off += n;
                if (dropAt > 0 && off >= dropAt) { System.out.println("DROP mid-transfer at " + off); dropAt = -1; activeSock.close(); return; }
            }
            System.out.println("file chunks sent up to " + off);
        } catch (Exception e) { System.out.println("send file: " + e); } }).start();
    }
    static String field(String json, String k) {
        Matcher m = Pattern.compile("\"" + k + "\":(\"[^\"]*\"|-?\\d+|true|false)").matcher(json);
        if (!m.find()) return null; String v = m.group(1); return v.startsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    static void handle(SSLSocket s) {
        try {
            s.setSoTimeout(60_000); // dead-link timer (edex-linkd follows keepalive_s; see link.policy below)
            s.startHandshake();
            System.out.println("TLS ok from " + s.getRemoteSocketAddress() + " alpn=" + s.getApplicationProtocol() + " proto=" + s.getSession().getProtocol() + " phoneFp=" + phoneFp);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream out = s.getOutputStream();
            if (links.isEmpty()) { activeOut = out; activeSock = s; }
            String myKind = null;
            try {
            long started = System.currentTimeMillis();
            boolean helloSeen = false;
            while (true) {
                if (dropAfterMs > 0 && helloSeen && System.currentTimeMillis() - started > dropAfterMs) { System.out.println("DROP link (test)"); dropAfterMs = 0; s.close(); return; }
                int len = in.readInt(); byte kind = in.readByte(); byte[] pl = new byte[len - 1]; in.readFully(pl);
                if (kind == 0x42) {
                    int hl = ((pl[0] & 0xff) << 24) | ((pl[1] & 0xff) << 16) | ((pl[2] & 0xff) << 8) | (pl[3] & 0xff);
                    String h = new String(pl, 4, hl, StandardCharsets.UTF_8); String id = field(h, "xfer_id"); long off = Long.parseLong(field(h, "offset"));
                    long have = received.getOrDefault(id, 0L);
                    if (off == have) {
                        try (FileOutputStream fo = new FileOutputStream("recv-" + id, true)) { fo.write(pl, 4 + hl, pl.length - 4 - hl); }
                        have += pl.length - 4 - hl; received.put(id, have);
                    }
                    String[] o = offers.get(id); long size = Long.parseLong(o[1]);
                    if (have == size || have % 1048576 < 262144) reliable("file.progress", "{\"xfer_id\":\"" + id + "\",\"received\":" + have + "}");
                    if (have == size) {
                        boolean ok = hex(sha(java.nio.file.Files.readAllBytes(new File("recv-" + id).toPath()))).equals(o[2]);
                        System.out.println("FILE RECEIVED " + o[0] + " " + size + " bytes sha " + (ok ? "OK" : "MISMATCH"));
                        reliable("file.done", "{\"xfer_id\":\"" + id + "\",\"ok\":" + ok + ",\"error\":" + (ok ? "null" : "\"sha256\"") + "}");
                    }
                    continue;
                }
                String json = new String(pl, StandardCharsets.UTF_8);
                System.out.println("<-  " + json);
                String t = field(json, "t");
                String seqS = field(json, "seq");
                if (seqS != null && Long.parseLong(seqS) > 0) {
                    long seq = Long.parseLong(seqS);
                    if (seq == lastRx + 1) { lastRx = seq; saveState(); }
                    send(out, "{\"t\":\"ack\",\"ack\":" + lastRx + ",\"b\":{}}");
                }
                switch (t) {
                    case "pair.request": {
                        if (!CODE.equals(field(json, "code"))) { send(out, "{\"t\":\"pair.result\",\"b\":{\"ok\":false,\"error\":\"code\"}}"); s.close(); return; }
                        byte[] lf = Base64.getUrlDecoder().decode(laptopFp), pf = Base64.getUrlDecoder().decode(phoneFp);
                        byte[] d = sha("edexlink-sas-v1".getBytes(), lf, pf, CODE.getBytes(StandardCharsets.UTF_8));
                        long n = ((d[0] & 0xffL) << 24) | ((d[1] & 0xffL) << 16) | ((d[2] & 0xffL) << 8) | (d[3] & 0xffL);
                        System.out.println("SAS " + String.format("%06d", n % 1000000));
                        Thread.sleep(3000);
                        byte[] lo = lf, hi = pf; if (Arrays.compareUnsigned(lf, pf) > 0) { lo = pf; hi = lf; }
                        String pairId = hex(sha(lo, hi));
                        lastRx = 0; nextSeq = 1; saveState(); // new pairing: fresh session counters
                        try (FileWriter w = new FileWriter("pair_id")) { w.write(pairId); }
                        System.out.println("PAIR_ID " + pairId);
                        send(out, "{\"t\":\"pair.result\",\"b\":{\"ok\":true,\"device_id\":\"" + DEVICE_ID + "\",\"name\":\"Fake laptop\",\"session\":\"" + session + "\",\"pair_id\":\"" + pairId + "\"}}");
                        break;
                    }
                    case "hello": {
                        helloSeen = true; started = System.currentTimeMillis();
                        send(out, "{\"t\":\"hello\",\"b\":{\"proto\":1,\"min_proto\":1,\"device_id\":\"" + DEVICE_ID + "\",\"name\":\"Fake laptop\",\"kind\":\"laptop\",\"app\":\"fake 1\",\"link\":\"" + field(json, "link") + "\",\"session\":\"" + session + "\",\"last_rx\":" + lastRx + ",\"features\":[\"status\",\"notif\",\"clip\",\"files\",\"find\",\"media\",\"calls\",\"texts\"]}}");
                        if (!session.equals(field(json, "session"))) System.out.println("SESSION MISMATCH (phone " + field(json, "session") + ")");
                        send(out, "{\"t\":\"link.candidates\",\"b\":{\"lan\":[{\"host\":\"10.0.2.2\",\"port\":" + PORT + "}]"
                            + (btAddr() != null ? ",\"bt\":{\"addr\":\"" + btAddr() + "\",\"rfcomm_uuid\":\"8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c10\",\"psm\":" + btPsm() + "}" : "") + "}}");
                        myKind = field(json, "link");
                        synchronized (FakeLaptop.class) {
                            Object[] old = links.put(myKind, new Object[]{out, s});
                            if (old != null && old[1] != s) try { ((Socket) old[1]).close(); } catch (IOException e) {}
                            useLink(links.containsKey("lan") ? "lan" : myKind);
                        }
                        if (outFile != null && phoneHas >= 0 && phoneHas < outFile.length()) { System.out.println("RESUME file from " + phoneHas); sendFileFrom(out, phoneHas); }
                        break;
                    }
                    case "ping": send(out, "{\"t\":\"pong\",\"b\":{\"n\":" + field(json, "n") + "}}"); break;
                    case "link.policy": try { s.setSoTimeout((Integer.parseInt(field(json, "keepalive_s")) * 2 + 10) * 1000); } catch (Exception e) {} System.out.println("POLICY " + new java.util.Date() + " keepalive_s=" + field(json, "keepalive_s") + " bulk_max_bt_bytes=" + field(json, "bulk_max_bt_bytes")); break;
                    case "link.p2p.offer": System.out.println("PHONE P2P OFFER mode=" + field(json, "mode") + " ssid=" + field(json, "ssid") + " pass=" + field(json, "passphrase")); break;
                    case "link.p2p.result": System.out.println("PHONE P2P RESULT ok=" + field(json, "ok") + " error=" + field(json, "error") + (p2pOfferAt > 0 ? " after " + (System.currentTimeMillis() - p2pOfferAt) + " ms (daemon gives up at 45000)" : "")); p2pOfferAt = 0; break;
                    case "link.p2p.close": System.out.println("PHONE P2P CLOSE"); break;
                    case "file.offer": {
                        String id = field(json, "xfer_id"); offers.put(id, new String[]{field(json, "name"), field(json, "size"), field(json, "sha256")});
                        long have = new File("recv-" + id).length(); received.put(id, have);
                        reliable("file.accept", "{\"xfer_id\":\"" + id + "\",\"offset\":" + have + "}"); break;
                    }
                    case "file.accept": phoneHas = Long.parseLong(field(json, "offset")); sendFileFrom(out, phoneHas); break;
                    case "file.progress": if (field(json, "xfer_id").equals(outId)) phoneHas = Long.parseLong(field(json, "received")); break;
                    case "file.done": System.out.println("PHONE file.done " + json); break;
                    case "pair.revoke": System.out.println("PHONE pair.revoke: unpaired"); new File("pair_id").delete(); break;
                    case "file.cancel": cancelled = field(json, "xfer_id"); System.out.println("PHONE file.cancel " + cancelled); break;
                    default: break;
                }
            }
            } finally {
                if (myKind != null) synchronized (FakeLaptop.class) {
                    Object[] l = links.get(myKind);
                    if (l != null && l[1] == s) {
                        links.remove(myKind);
                        System.out.println("LINK DOWN " + myKind + " (links " + links.keySet() + ")");
                        if (activeSock == s) {
                            activeOut = null; activeSock = null;
                            if (!links.isEmpty()) try { useLink(links.containsKey("lan") ? "lan" : links.keySet().iterator().next()); } catch (IOException e) {}
                        }
                    }
                }
            }
        } catch (EOFException e) { System.out.println("link closed by phone");
        } catch (Exception e) { System.out.println("link error: " + e); }
    }
}
