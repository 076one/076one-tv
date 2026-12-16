package com.o76one.tv;

import android.app.Application;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Log ring + persistent files/o76.log (trimmed from com.o76one.app.O76App). */
public class TvApp extends Application {
    private static final long MAX_LOG = 256L * 1024;
    private static final int RING = 300;
    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> ring = new ArrayDeque<>();
    private static volatile File logFile;
    private static final ThreadLocal<SimpleDateFormat> FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override protected SimpleDateFormat initialValue() { return new SimpleDateFormat("HH:mm:ss", Locale.US); }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        L.init(this);
        logFile = new File(getFilesDir(), "o76.log");
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                log("CRASH in thread " + t.getName() + ": " + sw);
            } catch (Throwable ignored) { }
            if (def != null) def.uncaughtException(t, e);
            else System.exit(2);
        });
        log("— 076one TV start (pid " + android.os.Process.myPid() + ")");
    }

    public static void log(String line) {
        String s = FMT.get().format(new Date()) + " " + (line == null ? "null" : line);
        synchronized (LOCK) {
            ring.addLast(s);
            while (ring.size() > RING) ring.removeFirst();
            File f = logFile;
            if (f == null) return;
            try {
                if (f.length() > MAX_LOG) {
                    File old = new File(f.getPath() + ".1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(old);
                }
                try (FileOutputStream o = new FileOutputStream(f, true)) {
                    o.write((s + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) { }
        }
    }

    /** last n lines of this process' log, newest first */
    public static String recent(int n) {
        synchronized (LOCK) {
            List<String> l = new ArrayList<>(ring);
            StringBuilder sb = new StringBuilder();
            for (int i = l.size() - 1, k = 0; i >= 0 && k < n; i--) {
                String s = l.get(i);
                if (s.contains(" WLOG ")) continue; // technical lines stay in the file only
                sb.append(s).append('\n');
                k++;
            }
            return sb.toString();
        }
    }
}
