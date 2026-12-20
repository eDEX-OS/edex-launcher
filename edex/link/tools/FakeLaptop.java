// SPDX-License-Identifier: AGPL-3.0-or-later
// Test tool, not shipped. Make laptop.p12 with keytool (EC secp256r1, alias laptop, storepass changeit), then:
//   java [-Ddrop=20000] FakeLaptop.java   (prints the pairing URI; the emulator reaches it at 10.0.2.2)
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
    static String DEVICE_ID = "0123456789abcdef0123456789abcdef";
    static String session = "11112222333344445555666677778888";
    static long lastRx = 0, nextSeq = 1;
    static String laptopFp;
    static volatile String phoneFp;
    static int dropAfterMs = Integer.getInteger("drop", 0);

    static String b64(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    static byte[] sha(byte[]... parts) throws Exception { MessageDigest d = MessageDigest.getInstance("SHA-256"); for (byte[] p : parts) d.update(p); return d.digest(); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }

    public static void main(String[] a) throws Exception {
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
        SSLServerSocket ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(47820);
        SSLParameters p = ss.getSSLParameters(); p.setProtocols(new String[]{"TLSv1.3"}); p.setNeedClientAuth(true);
        p.setApplicationProtocols(new String[]{"edexlink/1"}); ss.setSSLParameters(p);
        String uri = "edexlink://pair?v=1&id=" + DEVICE_ID + "&n=Fake%20laptop&fp=" + laptopFp + "&c=" + CODE + "&p=47820&h=10.0.2.2";
        System.out.println("URI " + uri); System.out.flush();
        while (true) { Socket s = ss.accept(); new Thread(() -> handle((SSLSocket) s)).start(); }
    }

    static void send(OutputStream o, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        synchronized (o) { DataOutputStream d = new DataOutputStream(o); d.writeInt(b.length + 1); d.writeByte(0x4A); d.write(b); d.flush(); }
        System.out.println("  -> " + json);
    }
    static String field(String json, String k) {
        Matcher m = Pattern.compile("\"" + k + "\":(\"[^\"]*\"|-?\\d+|true|false)").matcher(json);
        if (!m.find()) return null; String v = m.group(1); return v.startsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    static void handle(SSLSocket s) {
        try {
            s.startHandshake();
            System.out.println("TLS ok alpn=" + s.getApplicationProtocol() + " proto=" + s.getSession().getProtocol() + " phoneFp=" + phoneFp);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream out = s.getOutputStream();
            long started = System.currentTimeMillis();
            boolean helloSeen = false;
            while (true) {
                if (dropAfterMs > 0 && helloSeen && System.currentTimeMillis() - started > dropAfterMs) { System.out.println("DROP link (test)"); dropAfterMs = 0; s.close(); return; }
                int len = in.readInt(); byte kind = in.readByte(); byte[] pl = new byte[len - 1]; in.readFully(pl);
                String json = new String(pl, StandardCharsets.UTF_8);
                System.out.println("<-  " + json);
                String t = field(json, "t");
                String seqS = field(json, "seq");
                if (seqS != null && Long.parseLong(seqS) > 0) {
                    long seq = Long.parseLong(seqS);
                    if (seq == lastRx + 1) lastRx = seq;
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
                        send(out, "{\"t\":\"pair.result\",\"b\":{\"ok\":true,\"device_id\":\"" + DEVICE_ID + "\",\"name\":\"Fake laptop\",\"session\":\"" + session + "\",\"pair_id\":\"" + pairId + "\"}}");
                        break;
                    }
                    case "hello": {
                        helloSeen = true; started = System.currentTimeMillis();
                        send(out, "{\"t\":\"hello\",\"b\":{\"proto\":1,\"min_proto\":1,\"device_id\":\"" + DEVICE_ID + "\",\"name\":\"Fake laptop\",\"kind\":\"laptop\",\"app\":\"fake 1\",\"link\":\"" + field(json, "link") + "\",\"session\":\"" + session + "\",\"last_rx\":" + lastRx + ",\"features\":[\"status\",\"clip\"]}}");
                        if (!session.equals(field(json, "session"))) System.out.println("SESSION MISMATCH (phone " + field(json, "session") + ")");
                        send(out, "{\"t\":\"link.candidates\",\"b\":{\"lan\":[{\"host\":\"10.0.2.2\",\"port\":47820}]}}");
                        send(out, "{\"t\":\"link.use\",\"b\":{\"link\":\"" + field(json, "link") + "\"}}");
                        send(out, "{\"t\":\"clip.set\",\"seq\":" + (nextSeq++) + ",\"ack\":" + lastRx + ",\"b\":{\"text\":\"from fake laptop\",\"time\":1}}");
                        break;
                    }
                    case "ping": send(out, "{\"t\":\"pong\",\"b\":{\"n\":" + field(json, "n") + "}}"); break;
                    default: break;
                }
            }
        } catch (EOFException e) { System.out.println("link closed by phone");
        } catch (Exception e) { System.out.println("link error: " + e); }
    }
}
