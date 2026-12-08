package io.github.kriisshh.homedeck.keeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;

/**
 * Keeps the always-on phone's Wi-Fi from napping: a high-performance Wi-Fi lock, plus a tiny packet
 * to the router every 150 ms for chips that ignore the lock (Samsung's). It runs as a foreground
 * service with a silent, minimal notification, so Android doesn't stop it.
 */
public class KeeperService extends Service {
    private static final String CHANNEL = "keeper";
    private WifiManager.WifiLock wifiLock;

    static void start(Context c) {
        c.startForegroundService(new Intent(c, KeeperService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Relay Keeper", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_wifi)
                .setContentTitle("Keeping Wi-Fi responsive")
                .setContentText("For Home Deck and Wake-on-LAN")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        startForeground(1, n);

        WifiManager wm = getApplicationContext().getSystemService(WifiManager.class);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "homedeck:relay");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
        startPinger();
        startWatchdog();
    }

    // After weeks connected, the Wi-Fi link sometimes stalls: Android still shows it as connected,
    // but nothing gets through, not even to the router. Every minute, ping the router; after three
    // failures in a row, switch Wi-Fi off and on, which brings it back.
    private static final int WATCH_MS = 60_000;
    private static final int WATCH_FAILS = 3;

    private void startWatchdog() {
        Thread t = new Thread(() -> {
            int fails = 0;
            Boolean last = null;
            while (pinging) {
                try {
                    Thread.sleep(last == null ? 10_000 : WATCH_MS); // first check soon after start
                } catch (InterruptedException e) {
                    break;
                }
                java.net.InetAddress gw = gateway();
                if (gw == null) { fails = 0; continue; } // not on Wi-Fi at all: Android handles that
                boolean ok = routerAnswers(gw);
                if (last == null || last != ok) android.util.Log.i("RelayKeeper", "router check: " + (ok ? "answers" : "no answer"));
                last = ok;
                fails = ok ? 0 : fails + 1;
                if (fails < WATCH_FAILS) continue;
                android.util.Log.w("RelayKeeper", "router unreachable for " + fails + " checks - reconnecting Wi-Fi");
                WifiManager wm = getApplicationContext().getSystemService(WifiManager.class);
                wm.setWifiEnabled(false);
                try { Thread.sleep(4000); } catch (InterruptedException e) { break; }
                wm.setWifiEnabled(true);
                fails = 0;
                try { Thread.sleep(60_000); } catch (InterruptedException e) { break; } // let it reconnect
            }
        }, "keeper-watchdog");
        t.setDaemon(true);
        t.start();
    }

    /** True if the router answers on its web port: a connection or a refusal both prove the link works. */
    private static boolean routerAnswers(java.net.InetAddress gw) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(gw, 80), 3000);
                return true;
            } catch (java.net.ConnectException e) {
                String m = String.valueOf(e.getMessage());
                if (m.contains("ECONNREFUSED") || m.contains("refused")) return true; // it answered "no"
            } catch (java.net.SocketTimeoutException | java.net.NoRouteToHostException e) {
                // no answer at all: try once more, then count it as a failure
            } catch (Exception e) {
                return true; // can't tell: don't touch Wi-Fi
            }
        }
        return false;
    }

    // Samsung's Wi-Fi driver ignores the lock's "no power saving" request, but its chip stays awake
    // while it's sending. A tiny packet to the router every 150 ms (about 400 bytes/s, discarded by
    // the router) keeps incoming packets at ~3 ms instead of 0.3-3 s.
    private static final int PING_MS = 150;
    private volatile boolean pinging;

    private void startPinger() {
        if (pinging) return;
        pinging = true;
        Thread t = new Thread(() -> {
            byte[] payload = new byte[] { 'h', 'd' };
            java.net.DatagramSocket sock = null;
            int misses = 0;
            while (pinging) {
                try {
                    if (sock == null) sock = new java.net.DatagramSocket();
                    java.net.InetAddress gw = gateway();
                    if (gw != null) sock.send(new java.net.DatagramPacket(payload, payload.length, gw, 9)); // port 9: discard
                    else if (++misses % 200 == 1) android.util.Log.w("RelayKeeper", "no Wi-Fi gateway");
                } catch (Exception e) {
                    if (++misses % 200 == 1) android.util.Log.w("RelayKeeper", "keep-alive failed: " + e);
                    if (sock != null) sock.close();
                    sock = null;
                }
                try {
                    Thread.sleep(PING_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
            if (sock != null) sock.close();
        }, "keeper-ping");
        t.setDaemon(true);
        t.start();
    }

    private java.net.InetAddress gateway() {
        try {
            WifiManager wm = getApplicationContext().getSystemService(WifiManager.class);
            int gw = wm.getDhcpInfo().gateway;
            if (gw == 0) return null; // not on Wi-Fi
            byte[] b = { (byte) gw, (byte) (gw >> 8), (byte) (gw >> 16), (byte) (gw >> 24) };
            return java.net.InetAddress.getByAddress(b);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
        return START_STICKY; // restarted by Android if it's ever killed
    }

    @Override
    public void onDestroy() {
        pinging = false;
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
