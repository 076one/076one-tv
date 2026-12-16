package com.o76one.tv;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;

/**
 * v1.1 in-app updater (Android side; the network / parsing part is {@link Upd}). Asks GitHub for the latest release of
 * 076one/076one-tv; when its tag is newer than the installed versionName it shows the release notes and offers the
 * download. The APK for this TV's ABI is downloaded through the app's own local SOCKS5 port while the VPN is connected
 * (direct when not, or when the tunnel fails), checked (size, GitHub's SHA-256 digest when given, package name, newer
 * version, signing certificate == {@link Upd#CERT_SHA256}) and handed to the system installer
 * (content:// URI from ApkProvider on Android 7+, file:// on 5-6).
 * Optional quiet check at app start, at most once a day (setting, default on).
 */
final class Updater {
    private Updater() { }

    static final String MIME = "application/vnd.android.package-archive";
    private static final long DAY = 24L * 3600 * 1000;
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;

    private static SharedPreferences prefs(Context c) { return Core.prefs(c); }

    static boolean autoCheck(Context c) { return prefs(c).getBoolean("updAuto", true); }

    static void setAutoCheck(Context c, boolean on) { prefs(c).edit().putBoolean("updAuto", on).apply(); }

    static String ownName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    @SuppressWarnings("deprecation")
    static int ownCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; } catch (Exception e) { return 0; }
    }

    private static void init(Context c) {
        if (Upd.verifier == null) Upd.verifier = HttpsURLConnection.getDefaultHostnameVerifier();
        Upd.userAgent = "076one-TV/" + ownName(c) + " (Android " + Build.VERSION.RELEASE + ")";
    }

    /** the tunnel's SOCKS port while connected (0 = none: direct) */
    static int tunnelPort() {
        int st = TvVpnService.state;
        return st == TvVpnService.ST_ON || st == TvVpnService.ST_RECONNECTING ? TvVpnService.socksPort : 0;
    }

    interface Route { void run(int socksPort) throws Exception; }

    /** runs a network step through the tunnel first (when connected), then directly; returns the route used */
    static String viaBest(Route r) throws Exception {
        int port = tunnelPort();
        if (port > 0) {
            try {
                r.run(port);
                return "tunnel";
            } catch (Exception e) {
                if ("cancelled".equals(e.getMessage())) throw e;
                Core.log(L.t("به‌روزرسانی: از داخل تونل نشد (") + e.getMessage() + L.t(")؛ تلاش مستقیم"));
            }
        }
        r.run(0);
        return "direct";
    }

    static Upd.Info fetch(Context c) throws Exception {
        init(c);
        final String[] body = {null};
        String route = viaBest(port -> body[0] = Upd.getText(Upd.LATEST_URL, port, 512 * 1024));
        Upd.Info in = Upd.parse(body[0], Build.SUPPORTED_ABIS);
        Core.log("WLOG update check [" + route + "]: latest " + in.tag + ", installed v" + ownName(c) + ", apk " + in.file);
        return in;
    }

    /** quiet check at app start: at most once a day, only when the setting is on; shows a dialog only if newer */
    static void autoCheckOnStart(final MainActivity a) {
        if (!autoCheck(a) || busy) return;
        long now = System.currentTimeMillis(), last = prefs(a).getLong("updLast", 0);
        if (last > 0 && now - last < DAY && now >= last) return;
        prefs(a).edit().putLong("updLast", now).apply();
        check(a, true);
    }

    /** quiet = start-up check (no "up to date" / error dialogs) */
    static void check(final MainActivity a, final boolean quiet) {
        if (busy) { if (!quiet) a.toast(L.t("صبر کنید…")); return; }
        busy = true;
        final Context app = a.getApplicationContext();
        final AlertDialog wait = quiet ? null : a.dlg(L.t("به‌روزرسانی"))
                .setMessage(L.t("در حال بررسی به‌روزرسانی…") + (tunnelPort() > 0 ? L.t(" (از داخل تونل)") : "")).create();
        if (wait != null) a.showBig(wait);
        new Thread(() -> {
            Upd.Info in = null;
            String err = null;
            try { in = fetch(app); } catch (Exception e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
            busy = false;
            final Upd.Info fin = in;
            final String ferr = err;
            h.post(() -> {
                if (wait != null) try { wait.dismiss(); } catch (Exception ignored) { }
                if (a.isFinishing()) return;
                if (ferr != null) {
                    Core.log(L.t("بررسی به‌روزرسانی ناموفق: ") + ferr);
                    if (!quiet) msg(a, L.t("بررسی به‌روزرسانی ناموفق"), ferr);
                    return;
                }
                String own = ownName(app);
                if (Upd.compare(fin.version, own) > 0) offer(a, fin, own);
                else if (!quiet) msg(a, L.t("به‌روزرسانی"), L.t("شما آخرین نسخه را دارید") + " (v" + own + ")");
            });
        }, "o76tv-upd-check").start();
    }

    /** "new version" dialog: release notes (D-pad scrollable) + Download / Later */
    private static void offer(final MainActivity a, final Upd.Info in, String own) {
        LinearLayout v = a.box();
        TextView head = a.text(L.t("نسخهٔ نصب‌شده: ") + "v" + own + "\n" + L.t("نسخهٔ تازه: ") + in.tag
                + (in.size > 0 ? "  (" + Core.fmtBytes(in.size) + ", " + in.abi + ")" : ""), 18, MainActivity.TXT, true);
        v.addView(head);
        ScrollView sv = new ScrollView(a);
        sv.setFocusable(true);
        TextView notes = a.text(in.notes.isEmpty() ? "—" : in.notes, 15, MainActivity.DIM, false);
        notes.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        sv.addView(notes);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, a.dp(220));
        lp.topMargin = a.dp(12);
        v.addView(sv, lp);
        AlertDialog.Builder b = a.dlg(L.t("نسخهٔ تازه موجود است")).setView(v).setNegativeButton(L.t("بعداً"), null);
        if (in.url.isEmpty()) {
            notes.setText(L.t("فایل مناسب این دستگاه در این نسخه پیدا نشد.") + "\n\n" + notes.getText());
        } else {
            b.setPositiveButton(L.t("دانلود"), (d, w) -> download(a, in));
        }
        AlertDialog d = b.create();
        a.showBig(d);
        View pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) pos.requestFocus();
    }

    /** where the APK is downloaded: app cache (served by ApkProvider) on 7+, external cache (readable by the installer) on 5-6 */
    static File apkDir(Context c) {
        File d = null;
        if (Build.VERSION.SDK_INT < 24) d = c.getExternalCacheDir();
        if (d == null) d = c.getCacheDir();
        File u = new File(d, "update");
        //noinspection ResultOfMethodCallIgnored
        u.mkdirs();
        return u;
    }

    private static void download(final MainActivity a, final Upd.Info in) {
        if (busy) { a.toast(L.t("صبر کنید…")); return; }
        busy = true;
        final Context app = a.getApplicationContext();
        final boolean[] cancel = {false};
        LinearLayout v = a.box();
        final TextView tv = a.text(L.t("دانلود…"), 18, MainActivity.TXT, false);
        v.addView(tv);
        final ProgressBar pb = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, a.dp(24));
        lp.topMargin = a.dp(14);
        lp.bottomMargin = a.dp(8);
        v.addView(pb, lp);
        final AlertDialog dlg = a.dlg(L.t("به‌روزرسانی") + " " + in.tag).setView(v).setCancelable(false)
                .setNegativeButton(L.t("لغو"), (d, w) -> cancel[0] = true).create();
        a.showBig(dlg);
        new Thread(() -> {
            String err = null;
            String name = in.file.replaceAll("[^A-Za-z0-9._-]", "_");
            if (!name.endsWith(".apk")) name = name + ".apk";
            final File f = new File(apkDir(app), name);
            final File part = new File(f.getPath() + ".part");
            try {
                File[] old = apkDir(app).listFiles();
                if (old != null) for (File o : old) if (!o.getName().equals(f.getName())) //noinspection ResultOfMethodCallIgnored
                    o.delete();
                boolean have = f.isFile() && (in.size <= 0 || f.length() == in.size)
                        && (in.sha256.isEmpty() || Upd.sha256(f).equalsIgnoreCase(in.sha256));
                if (!have) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    init(app);
                    String route = viaBest(port -> {
                        try (FileOutputStream out = new FileOutputStream(part, false)) {
                            final String via = port > 0 ? L.t(" (از داخل تونل)") : L.t(" (مستقیم)");
                            Upd.download(in.url, port, out, in.size, (done, total) -> h.post(() -> {
                                tv.setText(L.t("دانلود") + via + ": " + Core.fmtBytes(done) + (total > 0 ? " / " + Core.fmtBytes(total) : ""));
                                if (total > 0) pb.setProgress((int) (done * 1000 / total));
                            }), () -> cancel[0]);
                        }
                    });
                    Core.log(L.t("به‌روزرسانی: دانلود شد [") + route + "] " + part.length() + " bytes");
                    if (!part.renameTo(f)) throw new Exception("rename failed");
                }
                h.post(() -> tv.setText(L.t("بررسی SHA-256 و امضای فایل…")));
                verify(app, f, in);
                Core.log(L.t("به‌روزرسانی: SHA-256 و امضا درست است؛ باز کردن نصب‌کنندهٔ سیستم"));
                if (Build.VERSION.SDK_INT < 24) //noinspection ResultOfMethodCallIgnored
                    f.setReadable(true, false);
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                if (e instanceof SecurityException) //noinspection ResultOfMethodCallIgnored
                    f.delete();
            } finally {
                busy = false;
            }
            final String ferr = err;
            h.post(() -> {
                try { dlg.dismiss(); } catch (Exception ignored) { }
                if (a.isFinishing()) return;
                if (ferr != null) {
                    if (cancel[0]) { a.toast(L.t("لغو شد")); return; }
                    Core.log(L.t("به‌روزرسانی ناموفق: ") + ferr);
                    msg(a, L.t("به‌روزرسانی ناموفق"), ferr);
                    return;
                }
                install(a, f);
            });
        }, "o76tv-upd-dl").start();
    }

    /** size, SHA-256 (GitHub digest), package, newer versionCode and signing certificate == Upd.CERT_SHA256 */
    @SuppressWarnings("deprecation")
    static void verify(Context c, File f, Upd.Info in) throws Exception {
        if (in.size > 0 && f.length() != in.size) throw new SecurityException("size " + f.length() + " ≠ " + in.size);
        if (!in.sha256.isEmpty()) {
            String sha = Upd.sha256(f);
            if (!sha.equalsIgnoreCase(in.sha256))
                throw new SecurityException("SHA-256 mismatch: " + sha.substring(0, 16) + "… ≠ " + in.sha256.substring(0, 16) + "…");
        }
        PackageManager pm = c.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), 0);
        if (pi == null) throw new SecurityException(L.t("فایل APK خوانده نشد"));
        if (!c.getPackageName().equals(pi.packageName)) throw new SecurityException("package " + pi.packageName);
        if (pi.versionCode <= ownCode(c)) throw new SecurityException("versionCode " + pi.versionCode + " ≤ " + ownCode(c));
        Set<String> certs = archiveCerts(pm, f);
        String how = "PackageManager";
        if (certs.isEmpty()) { certs = Upd.v1SignerCerts(f); how = "v1"; }
        if (certs.isEmpty()) throw new SecurityException(L.t("امضای فایل APK پیدا نشد"));
        for (String s : certs)
            if (!Upd.CERT_SHA256.equalsIgnoreCase(s))
                throw new SecurityException(L.t("فایل با کلید دیگری امضا شده: ") + s.substring(0, 16) + "…");
        Core.log("WLOG update apk " + f.getName() + " signer ok (" + how + ")");
    }

    /** SHA-256 of the archive's current signing certificate(s) as PackageManager reads them; empty = unreadable */
    @SuppressWarnings("deprecation")
    static Set<String> archiveCerts(PackageManager pm, File f) {
        Set<String> s = new HashSet<>();
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (pi != null && pi.signingInfo != null) {
                    if (pi.signingInfo.hasMultipleSigners()) {
                        Signature[] sg = pi.signingInfo.getApkContentsSigners();
                        if (sg != null) for (Signature x : sg) s.add(Upd.sha256(x.toByteArray()));
                    } else {
                        Signature[] sg = pi.signingInfo.getSigningCertificateHistory();
                        if (sg != null && sg.length > 0) s.add(Upd.sha256(sg[sg.length - 1].toByteArray())); // current signer
                    }
                }
            }
            if (s.isEmpty()) {
                PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
                if (pi != null && pi.signatures != null) for (Signature x : pi.signatures) s.add(Upd.sha256(x.toByteArray()));
            }
        } catch (Exception e) {
            Core.log("WLOG archive signatures: " + e);
            s.clear();
        }
        return s;
    }

    /** opens the system installer for a verified APK (asks for "install unknown apps" first on Android 8+) */
    static void install(final MainActivity a, final File f) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            AlertDialog d = a.dlg(L.t("اجازهٔ نصب"))
                    .setMessage(L.t("برای نصب نسخهٔ تازه، اجازهٔ «نصب برنامه‌های ناشناس» را به 076one TV بدهید، برگردید و دوباره «بررسی به‌روزرسانی» را بزنید (فایل دانلودشده دوباره استفاده می‌شود)."))
                    .setPositiveButton(L.t("باز کردن تنظیمات"), (x, w) -> {
                        try {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
                        } catch (Exception e) {
                            try { a.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); }
                            catch (Exception e2) { a.toast(L.t("صفحهٔ تنظیمات روی این تلویزیون پیدا نشد")); }
                        }
                    })
                    .setNegativeButton(L.t("لغو"), null).create();
            a.showBig(d);
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            if (Build.VERSION.SDK_INT >= 24) {
                i.setDataAndType(ApkProvider.uri(f), MIME);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                i.setDataAndType(Uri.fromFile(f), MIME);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Exception e) {
            msg(a, L.t("به‌روزرسانی ناموفق"), L.t("نصب‌کنندهٔ سیستم باز نشد: ") + e.getMessage());
        }
    }

    static void msg(MainActivity a, String title, String m) {
        if (a.isFinishing()) return;
        AlertDialog d = a.dlg(title).setMessage(m).setPositiveButton(L.t("بستن"), null).create();
        a.showBig(d);
        try { ((TextView) d.findViewById(android.R.id.message)).setTextSize(TypedValue.COMPLEX_UNIT_SP, 18); } catch (Exception ignored) { }
    }
}
