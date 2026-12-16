package com.o76one.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 076one TV: the parts of com.o76one.app.Core that the Firefox mode needs (log, prefs, system DNS, starting
 * lib/<abi>/libo76core.so, output pump, formatting). WARP / bridge / endpoint code removed.
 */
public final class Core {
    public interface LineCallback { void onLine(String line); }
    /** java.util.function is API 24+; these keep the app working on Android 5-6 (minSdk 21) */
    public interface Cancel { boolean getAsBoolean(); }

    public static void log(String s) { TvApp.log(s); }

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("o76", Context.MODE_PRIVATE); }

    public static File bin(Context c) { return new File(c.getApplicationInfo().nativeLibraryDir, "libo76core.so"); }

    public static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }

    public static String systemDns(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = null;
            if (android.os.Build.VERSION.SDK_INT >= 23) n = cm.getActiveNetwork();
            else {
                android.net.NetworkInfo act = cm.getActiveNetworkInfo();
                Network[] all = cm.getAllNetworks();
                if (act != null && all != null) for (Network x : all) {
                    android.net.NetworkInfo ni = cm.getNetworkInfo(x);
                    if (ni != null && ni.isConnected() && ni.getType() == act.getType()) { n = x; break; }
                }
            }
            if (n == null) return "";
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) return "";
            StringBuilder sb = new StringBuilder();
            for (InetAddress a : lp.getDnsServers()) {
                if (sb.length() > 0) sb.append(',');
                sb.append(a.getHostAddress());
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** starts libo76core.so (svpn) with the same environment the phone app uses */
    public static Process start(Context c, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(bin(c).getAbsolutePath());
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(c.getFilesDir());
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("O76_WATCH_STDIN", "1");
        env.put("O76_DNS", systemDns(c));
        return pb.start();
    }

    /** Reads output lines until the process ends; returns exit code. Blocking. */
    public static int pump(Process p, LineCallback cb) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                cb.onLine(line);
            }
        } catch (Exception ignored) { }
        try { return p.waitFor(); } catch (InterruptedException e) { return -1; }
    }

    public static String protoLabel(String p) { return "h3".equals(p) ? "HTTP/3" : "HTTP/2"; }

    public static String fmtSpeed(double bps) {
        if (bps < 1024) return String.format(Locale.US, "%.0f B/s", bps);
        if (bps < 1024 * 1024) return String.format(Locale.US, "%.1f KB/s", bps / 1024);
        return String.format(Locale.US, "%.2f MB/s", bps / 1024 / 1024);
    }

    public static String fmtBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024);
        return String.format(Locale.US, "%.2f GB", b / 1024.0 / 1024 / 1024);
    }

    private Core() { }
}
