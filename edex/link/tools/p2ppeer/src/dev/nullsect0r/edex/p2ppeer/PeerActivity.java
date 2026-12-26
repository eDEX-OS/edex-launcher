// SPDX-License-Identifier: AGPL-3.0-or-later
// Test tool, not shipped. The "laptop" side of eDEX Link's Wi-Fi Direct path on a second emulator:
//  - creates a Wi-Fi Direct group as owner with fixed credentials (FakeLaptop's p2poffer sends the same ones),
//  - listens on 0.0.0.0:<port> and bridges every TCP connection to FakeLaptop at <upstream>:<port>, so the
//    phone's TLS + hello run end to end against FakeLaptop over the real p2p interface.
// am start -n dev.nullsect0r.edex.p2ppeer/.PeerActivity --es ssid DIRECT-fk-eDEX --es pass fakepass123
//   --ei port 47820 [--es upstream 10.0.2.2] [--ez group false]  (group false: only bridge, e.g. on the phone's hotspot)
//   [--ez discover true]  (only scan for peers and log them)
// Logs to logcat tag P2pPeer.
// Rig (emulator 37: Wi-Fi is netsim, shared by all emulators of the host user; restart every emulator after
// netsimd restarts): phone AVD paired with FakeLaptop -Dport=P; peer AVD: adb root, install with -g, start with
// --ei port P; wait for "GROUP formed=true owner=true addr=/192.168.49.1"; FakeLaptop `p2poffer 192.168.49.1`
// -> phone joins, dials 192.168.49.1:P (ACCEPT line here), FakeLaptop prints the result and answer time.
// Failure path: `p2poffer 192.168.49.1 DIRECT-zz-none nopass1234` (no such group) -> ok:false; then `p2preq`.
// Hotspot: the laptop side joins the phone's LocalOnlyHotspot with `cmd wifi connect-network <ssid> wpa2 <pass>`
// (root) on the peer, starts this app with --ez group false, and FakeLaptop `p2pcand <peer address there>`.
package dev.nullsect0r.edex.p2ppeer;

import android.app.Activity;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

public class PeerActivity extends Activity {
    static final String TAG = "P2pPeer";
    WifiP2pManager mgr;
    WifiP2pManager.Channel ch;
    TextView view;
    volatile ServerSocket server;
    final Handler main = new Handler(Looper.getMainLooper());

    void log(String s) {
        Log.i(TAG, s);
        main.post(() -> view.append(s + "\n"));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new TextView(this);
        setContentView(view);
        String ssid = getIntent().getStringExtra("ssid");
        String pass = getIntent().getStringExtra("pass");
        int port = getIntent().getIntExtra("port", 47820);
        String upstream = getIntent().getStringExtra("upstream");
        if (upstream == null) upstream = "10.0.2.2";
        boolean group = getIntent().getBooleanExtra("group", true);
        mgr = getSystemService(WifiP2pManager.class);
        ch = mgr.initialize(this, getMainLooper(), () -> log("channel disconnected"));
        if (getIntent().getBooleanExtra("discover", false)) { discover(); return; }
        startBridge(port, upstream);
        if (!group) return;
        mgr.removeGroup(ch, null);
        main.postDelayed(() -> createGroup(ssid == null ? "DIRECT-fk-eDEX" : ssid, pass == null ? "fakepass123" : pass), 1500);
    }

    @SuppressWarnings("MissingPermission")
    void createGroup(String ssid, String pass) {
        WifiP2pConfig cfg = new WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass)
            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ).build();
        mgr.createGroup(ch, cfg, new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { log("createGroup accepted"); main.postDelayed(PeerActivity.this::report, 2000); }
            @Override public void onFailure(int r) { log("createGroup FAILED reason=" + r); }
        });
    }

    /** --ez discover true: only scan for Wi-Fi Direct peers every 15 s and log them (is anyone on the medium?). */
    @SuppressWarnings("MissingPermission")
    void discover() {
        mgr.discoverPeers(ch, new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { log("discoverPeers started"); }
            @Override public void onFailure(int r) { log("discoverPeers FAILED reason=" + r); }
        });
        main.postDelayed(() -> mgr.requestPeers(ch, peers -> {
            log("PEERS " + peers.getDeviceList().size());
            for (android.net.wifi.p2p.WifiP2pDevice d : peers.getDeviceList())
                log("PEER name=" + d.deviceName + " addr=" + d.deviceAddress + " status=" + d.status + " go=" + d.isGroupOwner());
            discover();
        }), 15_000);
    }

    @SuppressWarnings("MissingPermission")
    void report() {
        mgr.requestConnectionInfo(ch, info -> log("GROUP formed=" + info.groupFormed + " owner=" + info.isGroupOwner + " addr=" + info.groupOwnerAddress));
        mgr.requestGroupInfo(ch, (WifiP2pGroup g) -> {
            if (g == null) { log("GROUP none"); return; }
            log("GROUP ssid=" + g.getNetworkName() + " pass=" + g.getPassphrase() + " freq=" + g.getFrequency()
                + " iface=" + g.getInterface() + " clients=" + g.getClientList().size());
        });
        main.postDelayed(this::report, 10_000);
    }

    void startBridge(int port, String upstream) {
        new Thread(() -> {
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress("0.0.0.0", port));
                server = ss;
                log("bridge listening on " + port + " -> " + upstream + ":" + port);
                while (true) {
                    Socket in = ss.accept();
                    log("ACCEPT from " + in.getRemoteSocketAddress() + " on " + in.getLocalAddress());
                    new Thread(() -> {
                        try {
                            Socket out = new Socket();
                            out.connect(new InetSocketAddress(upstream, port), 5000);
                            pipe(in, out, "phone->laptop");
                            pipe(out, in, "laptop->phone");
                        } catch (Exception e) { log("upstream failed: " + e); try { in.close(); } catch (Exception x) {} }
                    }).start();
                }
            } catch (Exception e) { log("bridge stopped: " + e); }
        }).start();
    }

    void pipe(Socket a, Socket b, String name) {
        new Thread(() -> {
            long n = 0;
            byte[] buf = new byte[65536];
            try (InputStream i = a.getInputStream(); OutputStream o = b.getOutputStream()) {
                int r;
                while ((r = i.read(buf)) > 0) { o.write(buf, 0, r); n += r; }
            } catch (Exception e) { /* closed */ }
            log(name + " closed after " + n + " bytes");
            try { a.close(); } catch (Exception e) {}
            try { b.close(); } catch (Exception e) {}
        }).start();
    }

    @Override protected void onDestroy() {
        if (mgr != null) mgr.removeGroup(ch, null);
        try { if (server != null) server.close(); } catch (Exception e) {}
        super.onDestroy();
    }
}
