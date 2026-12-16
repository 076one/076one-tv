package com.o76one.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileDescriptor;
import java.io.OutputStream;

/**
 * 076one TV VPN service: the Firefox-mode path of com.o76one.app.O76VpnService (v1.8.8), everything else removed.
 * TUN -> lib/<abi>/libo76core.so "svpn -tolerant -dnsudp" (fd passed over a unix socket, SCM_RIGHTS) -> libfpn's
 * local SOCKS5 port. Reliability rules kept from v1.8.5: NODATA or libfpn exiting restarts ONLY libfpn on the same
 * SOCKS port (svpn + TUN keep running); a failed restart falls back to a full restart (TUN kept); backoff
 * 2/5/10/20/30 s; never gives up unless the account is signed out or the monthly quota is used up.
 */
public class TvVpnService extends VpnService {
    public static final String ACTION_CONNECT = "com.o76one.tv.CONNECT";
    public static final String ACTION_STOP = "com.o76one.tv.STOP";
    public static final int ST_OFF = 0, ST_CONNECTING = 1, ST_ON = 2, ST_RECONNECTING = 3, ST_ERROR = 4;
    private static final int MTU = 1280;
    private static final long[] BACKOFF = {2000, 5000, 10000, 20000, 30000};

    // shared state read by MainActivity (same process)
    public static volatile int state = ST_OFF;
    public static volatile String stateMsg = "";
    public static volatile String proto = "", location = "", exitIp = "", foxQuota = "";
    public static volatile long rxTotal, txTotal, realRtt;
    public static volatile double downBps, upBps;
    public static volatile int attempts;
    /** libfpn's local SOCKS5 port while a tunnel runs (0 = none); the updater downloads through it */
    public static volatile int socksPort;

    private volatile ParcelFileDescriptor tun;
    private volatile Process proc;           // svpn
    private volatile Fox.Run fRun;           // libfpn
    private volatile int fAttempts;          // restarts in a row without data (backoff index)
    private volatile boolean fRecovering;    // a libfpn-only restart is running
    private volatile boolean fFatal;         // signed out / quota used up
    private volatile boolean stopping;
    private volatile boolean switchReq;
    private volatile String switchWhy = "";
    private volatile int gen;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopVpn(L.t("قطع شد"));
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_CONNECT.equals(action)) {
            stopVpn(null);
            stopping = false;
            final int myGen = ++gen;
            startForegroundCompat();
            new Thread(() -> connect(myGen), "o76tv-vpn").start();
        }
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("vpn", "VPN", NotificationManager.IMPORTANCE_LOW));
                b = new Notification.Builder(this, "vpn");
            } else {
                b = new Notification.Builder(this);
            }
            PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setContentTitle("076one TV").setContentText(L.t("VPN فعال است"))
                    .setSmallIcon(android.R.drawable.ic_lock_lock).setContentIntent(pi).setOngoing(true);
            startForeground(1, b.build());
        } catch (Exception e) {
            Core.log("notification: " + e);
        }
    }

    private boolean cancelled(int myGen) { return stopping || myGen != gen; }

    private void connect(int myGen) {
        state = ST_CONNECTING;
        stateMsg = L.t("Firefox: ورود با توکن حساب و ساخت تونل… (تا ۲ دقیقه)");
        proto = location = exitIp = foxQuota = "";
        rxTotal = txTotal = 0;
        downBps = upBps = 0;
        realRtt = 0;
        fAttempts = 0;
        attempts = 0;
        fRecovering = false;
        fFatal = false;
        try {
            if (!Fox.available(this)) throw new Exception(L.t("هستهٔ Firefox روی این دستگاه نصب نیست"));
            int port = foxStartLoop(myGen, 0, null);
            if (cancelled(myGen)) return;

            Builder b = new Builder();
            b.setSession("076one TV");
            b.setMtu(MTU);
            b.addAddress("10.76.0.2", 32);
            b.addRoute("0.0.0.0", 0);
            b.addDnsServer("1.1.1.1");
            b.addDnsServer("1.0.0.1");
            try {
                b.addAddress("fd00:76::2", 128);
                b.addRoute("::", 0);
                b.addDnsServer("2606:4700:4700::1111");
            } catch (Exception e) {
                Core.log("ipv6 skipped: " + e.getMessage());
            }
            // our own core processes must NOT go through the VPN (avoids a loop)
            b.addDisallowedApplication(getPackageName());
            PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setConfigureIntent(pi);
            tun = b.establish();
            if (tun == null) throw new Exception(L.t("اجازهٔ VPN داده نشده"));

            while (!cancelled(myGen)) {
                switchReq = false;
                int code = runSvpn(port, myGen);
                if (cancelled(myGen)) return;
                if (!switchReq) switchWhy = "svpn exited (code " + code + ")";
                // full restart (svpn died, or a libfpn-only restart failed). Never gives up: backoff 2/5/10/20/30 s
                // until the user disconnects; only signing out / an empty quota ends it. The TUN stays.
                long w = System.currentTimeMillis() + 5000;
                while (fRecovering && System.currentTimeMillis() < w) Thread.sleep(100);
                stopFox();
                if (fFatal) {
                    if (!stateMsg.startsWith(L.t("خطا"))) stateMsg = L.t("خطا: ") + switchWhy;
                    break;
                }
                fAttempts++;
                attempts = fAttempts;
                Core.log(L.t("Firefox کار نکرد (") + switchWhy + L.t(")؛ اتصال دوباره #") + fAttempts);
                Core.log("WLOG firefox full restart #" + fAttempts + " (libfpn + svpn; tun kept)");
                state = ST_RECONNECTING;
                stateMsg = L.t("Firefox: اتصال دوباره #") + fAttempts + "…";
                realRtt = 0;
                port = foxStartLoop(myGen, 0, null);
            }
            if (!cancelled(myGen)) {
                state = ST_ERROR;
                Core.log(stateMsg);
                shutdown();
            }
        } catch (Exception e) {
            if (cancelled(myGen)) return;
            state = ST_ERROR;
            stateMsg = L.t("خطا: ") + e.getMessage();
            Core.log(stateMsg);
            shutdown();
        }
    }

    private void shutdown() {
        killProc();
        stopFox();
        closeTun();
        try { stopForeground(true); } catch (Exception ignored) { }
        stopSelf();
    }

    /** starts libfpn (own account's token) and waits for its verified tunnel; returns its SOCKS port */
    private int foxPlan(final int myGen, int port, final Process svpn) throws Exception {
        Fox.Run r = Fox.startTunnel(this, () -> cancelled(myGen) || (svpn != null && proc != svpn), port);
        if (cancelled(myGen) || (svpn != null && proc != svpn)) {
            Fox.stop(r);
            throw new InterruptedException("cancelled");
        }
        fRun = r;
        socksPort = r.port;
        proto = r.proto.isEmpty() ? "h2" : r.proto;
        location = r.loc;
        exitIp = r.exit;
        foxQuota = r.quota.isEmpty() ? "" : Fox.quotaFa(r.quota);
        return r.port;
    }

    /**
     * starts libfpn, retrying with backoff 2/5/10/20/30 s until it is up or the user disconnects. Throws at once
     * when the account is signed out or the monthly quota is used up.
     * port > 0 / svpn != null: libfpn-only restart on the same SOCKS port (svpn keeps running); one attempt only.
     */
    private int foxStartLoop(final int myGen, int port, final Process svpn) throws Exception {
        while (true) {
            if (cancelled(myGen) || (svpn != null && proc != svpn)) throw new InterruptedException("cancelled");
            if (fAttempts > 0) {
                long d = BACKOFF[Math.min(fAttempts - 1, BACKOFF.length - 1)];
                Core.log("WLOG firefox reconnect #" + fAttempts + " in " + d / 1000 + " s");
                long until = System.currentTimeMillis() + d;
                while (System.currentTimeMillis() < until) {
                    if (cancelled(myGen) || (svpn != null && proc != svpn)) throw new InterruptedException("cancelled");
                    long left = (until - System.currentTimeMillis() + 999) / 1000;
                    stateMsg = L.t("Firefox: اتصال دوباره #") + fAttempts + L.t(" — ") + left + L.t(" ثانیه دیگر…");
                    Thread.sleep(250);
                }
                stateMsg = L.t("Firefox: اتصال دوباره #") + fAttempts + "…";
            }
            try {
                return foxPlan(myGen, port, svpn);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                if (cancelled(myGen)) throw new InterruptedException("cancelled");
                if (!Fox.signedIn(this)) { fFatal = true; throw e; }
                Fox.Run fr = fRun;
                if (fr != null && Fox.quotaEmpty(fr.quota)) { fFatal = true; throw e; }
                if (svpn != null) throw e; // libfpn-only restart: the caller falls back to a full restart
                fAttempts++;
                attempts = fAttempts;
                Core.log(L.t("خطا: ") + e.getMessage());
                Core.log("WLOG firefox start failed; reconnect #" + fAttempts);
                if (state == ST_ON) state = ST_RECONNECTING;
            }
        }
    }

    /** svpn saw no data or libfpn exited: restart only libfpn on the same SOCKS port after the backoff delay */
    private void foxRestart(final Process svpn, final int myGen, final String why) {
        synchronized (this) {
            if (fRecovering || switchReq) { Core.log("WLOG firefox " + why + " while restarting; waiting"); return; }
            fRecovering = true;
        }
        new Thread(() -> {
            try {
                Fox.Run old = fRun;
                int port = old != null ? old.port : 0;
                fRun = null; // ends the old watcher
                Fox.stopWait(old);
                fAttempts++;
                attempts = fAttempts;
                state = ST_RECONNECTING;
                realRtt = 0;
                Core.log(L.t("Firefox کار نکرد (") + why + L.t(")؛ اتصال دوباره #") + fAttempts);
                Core.log("WLOG firefox restart #" + fAttempts + ": " + why + " -> libfpn restart on socks port " + port + " (svpn and tun kept)");
                foxStartLoop(myGen, port, svpn);
                Fox.Run r = fRun;
                if (r != null) watchFox(r, svpn, myGen);
                stateMsg = L.t("Firefox: دوباره وصل شد، بررسی داده…");
            } catch (InterruptedException e) {
                // disconnected, or svpn ended (the main loop restarts both)
            } catch (Exception e) {
                if (cancelled(myGen) || proc != svpn) return;
                Core.log(L.t("خطا: ") + e.getMessage());
                Core.log("WLOG firefox restart failed (" + e.getMessage() + ") -> full restart");
                if (fFatal) stateMsg = L.t("خطا: ") + e.getMessage();
                if (!switchReq) {
                    switchReq = true;
                    switchWhy = "FIREFOX: " + e.getMessage();
                    killProc();
                }
            } finally {
                fRecovering = false;
            }
        }, "o76tv-fox-restart").start();
    }

    /** libfpn exiting (account rejected, quota used up, tunnel failed) */
    private void watchFox(final Fox.Run r, final Process svpn, final int myGen) {
        new Thread(() -> {
            while (!cancelled(myGen) && fRun == r && proc == svpn) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                if (!r.quota.isEmpty()) foxQuota = Fox.quotaFa(r.quota);
                if (r.dead && !switchReq && proc == svpn && fRun == r) {
                    String why = "FIREFOX-EXIT" + (r.err.isEmpty() ? "" : " " + r.err);
                    if (!Fox.signedIn(this) || Fox.quotaEmpty(r.quota)) {
                        fFatal = true;
                        stateMsg = L.t("خطا: Firefox: ") + (r.err.isEmpty() ? L.t("حساب خارج شد یا سهمیه تمام شد") : r.err);
                        switchReq = true;
                        switchWhy = why;
                        killProc();
                    } else {
                        foxRestart(svpn, myGen, why);
                    }
                    return;
                }
            }
        }, "o76tv-fox-watch").start();
    }

    private void stopFox() {
        Fox.Run r = fRun;
        fRun = null;
        socksPort = 0;
        Fox.stop(r);
    }

    /** runs o76core svpn (TUN -> libfpn SOCKS5) until it exits; returns its exit code */
    private int runSvpn(final int port, final int myGen) throws Exception {
        final File sock = new File(getFilesDir(), "tun.sock");
        Core.log(L.t("اتصال [Firefox]: SOCKS 127.0.0.1:") + port);
        // Firefox tolerance (50 s + 3 failed probes, overlapping probes, any relayed byte = liveness, no FAILS),
        // IPv6 kept; -dnsudp: libfpn answers DNS (UDP ASSOCIATE) with encrypted DNS inside its tunnel
        final Process p = Core.start(this, "svpn", "-socks", "127.0.0.1:" + port, "-mtu", String.valueOf(MTU),
                "-tolerant", "-nodata", "50s", "-dnsudp", "-sock", sock.getAbsolutePath());
        proc = p;
        Fox.Run fr = fRun;
        if (fr != null) watchFox(fr, p, myGen);
        final long[] last = {0, 0, System.currentTimeMillis()};
        final long[] base = {rxTotal, txTotal};
        return Core.pump(p, line -> {
            if (line.equals("READY")) {
                try {
                    sendFd(sock.getAbsolutePath(), tun.getFileDescriptor());
                } catch (Exception e) {
                    Core.log("send fd failed: " + e);
                }
            } else if (line.equals("STATE up")) {
                boolean first = state != ST_ON;
                state = ST_ON;
                stateMsg = L.t("متصل");
                Fox.Run r = fRun;
                if (r != null) { proto = r.proto.isEmpty() ? proto : r.proto; location = r.loc; exitIp = r.exit; }
                if (fAttempts > 0) Core.log("WLOG firefox data flows again (reconnects reset)");
                fAttempts = 0;
                attempts = 0;
                if (first) Core.log(L.t("متصل شد: ") + Core.protoLabel(proto) + " " + location + (exitIp.isEmpty() ? "" : L.t(" — خروجی ") + exitIp));
            } else if (line.equals("STATE down")) {
                if (state == ST_ON || state == ST_CONNECTING) {
                    state = ST_RECONNECTING;
                    stateMsg = L.t("اتصال قطع شد، تلاش دوباره…");
                }
            } else if (line.startsWith("RTT ")) {
                try { realRtt = Long.parseLong(line.substring(4).trim()); } catch (Exception ignored) { }
            } else if (line.startsWith("NODATA ")) {
                Core.log(L.t("متصل ولی داده‌ای برنمی‌گردد (") + line + ")");
                if (!cancelled(myGen) && !switchReq) {
                    stateMsg = L.t("داده رد نمی‌شود؛ اتصال دوباره Firefox…");
                    foxRestart(p, myGen, line);
                }
            } else if (line.startsWith("STAT ")) {
                String[] s = line.split(" ");
                try {
                    long rx = base[0] + Long.parseLong(s[1]), tx = base[1] + Long.parseLong(s[2]);
                    long now = System.currentTimeMillis();
                    double dt = Math.max(0.2, (now - last[2]) / 1000.0);
                    if (last[0] > 0 || last[1] > 0) {
                        downBps = (rx - last[0]) / dt;
                        upBps = (tx - last[1]) / dt;
                    }
                    last[0] = rx; last[1] = tx; last[2] = now;
                    rxTotal = rx; txTotal = tx;
                } catch (Exception ignored) { }
            } else if (line.startsWith("WERR ")) {
                Core.log("svpn: " + line.substring(5));
            } else if (line.startsWith("ERR")) {
                stateMsg = L.t("خطا: ") + line.substring(3).trim();
                Core.log(line);
            } else if (line.startsWith("WLOG ") || line.startsWith("FAILS ") || line.startsWith("STATE ")) {
                Core.log(line);
            } else {
                Core.log(line);
            }
        });
    }

    private static void sendFd(String path, FileDescriptor fd) throws Exception {
        LocalSocket ls = new LocalSocket();
        try {
            ls.connect(new LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM));
            ls.setFileDescriptorsForSend(new FileDescriptor[]{fd});
            OutputStream os = ls.getOutputStream();
            os.write(42);
            os.flush();
            Thread.sleep(200);
        } finally {
            ls.close();
        }
    }

    private void killProc() {
        Process p = proc;
        proc = null;
        if (p != null) {
            try { p.getOutputStream().close(); } catch (Exception ignored) { }
            p.destroy();
        }
    }

    private void closeTun() {
        ParcelFileDescriptor t = tun;
        tun = null;
        if (t != null) try { t.close(); } catch (Exception ignored) { }
    }

    private void stopVpn(String msg) {
        stopping = true;
        killProc();
        stopFox();
        closeTun();
        downBps = upBps = 0;
        foxQuota = "";
        attempts = 0;
        if (msg != null) {
            state = ST_OFF;
            stateMsg = msg;
        }
        try { stopForeground(true); } catch (Exception ignored) { }
    }

    @Override
    public void onRevoke() {
        stopVpn(L.t("VPN توسط سیستم قطع شد"));
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopVpn(state == ST_ERROR ? null : L.t("قطع شد"));
        super.onDestroy();
    }
}
