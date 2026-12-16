package com.o76one.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * 076one TV: one 10-foot screen for the Firefox mode. Header (name + ⚙), a big Connect / Disconnect button,
 * live status, and three option rows (location, transport, account). Every control is D-pad focusable with a
 * visible focus ring. Sign-in, CAPTCHA, code, pickers and settings are dialogs.
 */
public class MainActivity extends Activity {
    private static final int REQ_VPN = 76;
    static final int BG = Color.rgb(12, 16, 26), CARD = Color.rgb(24, 31, 46), CARD_F = Color.rgb(40, 52, 76),
            ACCENT = Color.rgb(255, 122, 26), TXT = Color.rgb(236, 240, 247), DIM = Color.rgb(150, 162, 184),
            GREEN = Color.rgb(34, 197, 94), RED = Color.rgb(239, 68, 68), AMBER = Color.rgb(245, 158, 11);

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView connectBtn, stateTv, msgTv, protoTv, locTv, speedTv, quotaTv, logTv;
    private TextView serverBtn, transportBtn, accountBtn;
    private volatile String idleQuota = "";
    private volatile boolean busy; // sign-in / refresh running

    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();
        // v1.1: quiet update check (setting, default on), at most once a day; not again after a language change
        if (b == null) h.postDelayed(() -> { if (!isFinishing()) Updater.autoCheckOnStart(this); }, 5000);
    }

    @Override protected void onResume() {
        super.onResume();
        h.post(tick);
        loadIdleStatus();
        if (Fox.servers(this).isEmpty()) refreshServersBg(false);
    }

    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }

    // ---------------- ui helpers ----------------
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    static GradientDrawable round(int color, int radius, int strokeW, int strokeC) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        if (strokeW > 0) g.setStroke(strokeW, strokeC);
        return g;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        return t;
    }

    /** D-pad button: dark card, orange ring + lighter fill + slight zoom when focused */
    TextView button(String s, float sp, int radius) {
        TextView t = text(s, sp, TXT, true);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setPadding(dp(24), dp(14), dp(24), dp(14));
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, round(CARD_F, radius, dp(4), ACCENT));
        sl.addState(new int[]{android.R.attr.state_pressed}, round(CARD_F, radius, dp(4), ACCENT));
        sl.addState(new int[]{}, round(CARD, radius, dp(2), Color.rgb(48, 58, 80)));
        t.setBackground(sl);
        t.setOnFocusChangeListener((v, f) -> v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(120).start());
        return t;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(48), dp(27), dp(48), dp(24));
        root.setLayoutDirection(L.dir());

        // header: app name + ⚙ (minimal)
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text("076one TV", 30, TXT, true);
        head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView gear = button("⚙", 26, dp(32));
        gear.setPadding(dp(18), dp(6), dp(18), dp(6));
        gear.setContentDescription(L.t("تنظیمات"));
        gear.setOnClickListener(v -> settingsDialog());
        head.addView(gear);
        root.addView(head);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        blp.topMargin = dp(16);
        root.addView(body, blp);

        // start column: big connect button + state
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER);
        connectBtn = button(L.t("اتصال"), 34, dp(130));
        connectBtn.setOnClickListener(v -> toggle());
        left.addView(connectBtn, new LinearLayout.LayoutParams(dp(260), dp(260)));
        stateTv = text("", 28, TXT, true);
        stateTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(16);
        left.addView(stateTv, slp);
        msgTv = text("", 18, DIM, false);
        msgTv.setGravity(Gravity.CENTER);
        msgTv.setMaxLines(3);
        left.addView(msgTv, new LinearLayout.LayoutParams(dp(380), ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 4));

        // end column: status card + option rows
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, dp(20), 0, 0));
        card.setPadding(dp(28), dp(18), dp(28), dp(18));
        protoTv = text("", 22, TXT, false);
        locTv = text("", 22, TXT, false);
        speedTv = text("", 22, TXT, false);
        quotaTv = text("", 22, TXT, false);
        for (TextView t : new TextView[]{protoTv, locTv, speedTv, quotaTv}) {
            t.setPadding(0, dp(4), 0, dp(4));
            card.addView(t);
        }
        right.addView(card);

        serverBtn = optionRow(right);
        serverBtn.setOnClickListener(v -> serverDialog());
        transportBtn = optionRow(right);
        transportBtn.setOnClickListener(v -> transportDialog());
        accountBtn = optionRow(right);
        accountBtn.setOnClickListener(v -> { if (Fox.signedIn(this)) signOutDialog(); else signInDialog(); });

        logTv = text("", 15, DIM, false);
        logTv.setMaxLines(2);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(12);
        right.addView(logTv, llp);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 6);
        rlp.setMarginStart(dp(32));
        body.addView(right, rlp);

        setContentView(root);
        connectBtn.requestFocus();
        // D-pad: from the big button, right/left (by layout direction) goes to the option rows
        connectBtn.setNextFocusRightId(View.NO_ID);
        refresh();
    }

    private TextView optionRow(LinearLayout parent) {
        TextView t = button("", 22, dp(16));
        t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(t, lp);
        return t;
    }

    // ---------------- status ----------------
    private void refresh() {
        int st = TvVpnService.state;
        boolean on = st == TvVpnService.ST_ON, off = st == TvVpnService.ST_OFF || st == TvVpnService.ST_ERROR;
        connectBtn.setText(off ? L.t("اتصال") : L.t("قطع"));
        String s;
        int col;
        switch (st) {
            case TvVpnService.ST_ON: s = L.t("متصل"); col = GREEN; break;
            case TvVpnService.ST_CONNECTING: s = L.t("در حال اتصال…"); col = AMBER; break;
            case TvVpnService.ST_RECONNECTING: s = L.t("اتصال دوباره") + (TvVpnService.attempts > 0 ? " #" + TvVpnService.attempts : "") + "…"; col = AMBER; break;
            case TvVpnService.ST_ERROR: s = L.t("خطا"); col = RED; break;
            default: s = L.t("قطع شد"); col = DIM;
        }
        stateTv.setText(s);
        stateTv.setTextColor(col);
        connectBtn.setTextColor(off ? TXT : on ? GREEN : AMBER);
        String m = TvVpnService.stateMsg;
        msgTv.setText(m == null || m.equals(s) ? "" : m);

        String p = TvVpnService.proto;
        protoTv.setText(L.t("پروتکل: ") + (off || p.isEmpty() ? Fox.transportLabel(Fox.transport(this)) : Core.protoLabel(p)));
        String loc = off ? serverLabel(Fox.server(this)) : (TvVpnService.location.isEmpty() ? "—" : TvVpnService.location)
                + (TvVpnService.exitIp.isEmpty() ? "" : "  (" + TvVpnService.exitIp + ")");
        locTv.setText(L.t("مکان: ") + loc);
        speedTv.setText("↓ " + Core.fmtSpeed(off ? 0 : TvVpnService.downBps) + "    ↑ " + Core.fmtSpeed(off ? 0 : TvVpnService.upBps)
                + (on && TvVpnService.realRtt > 0 ? "    " + TvVpnService.realRtt + " ms" : ""));
        String q = TvVpnService.foxQuota;
        if (q.isEmpty()) q = idleQuota;
        quotaTv.setText(L.t("سهمیهٔ ماهانه: ") + (q.isEmpty() ? "—" : q));

        serverBtn.setText(L.t("مکان سرور:  ") + serverLabel(Fox.server(this)));
        transportBtn.setText(L.t("انتقال:  ") + Fox.transportLabel(Fox.transport(this)));
        accountBtn.setText(Fox.signedIn(this) ? L.t("حساب Firefox:  ") + Fox.email(this) + L.t("  (خروج)")
                : L.t("ورود با حساب Firefox"));
        String lg = TvApp.recent(1).trim();
        logTv.setText(lg.length() > 9 ? lg.substring(9) : lg);
    }

    private void loadIdleStatus() {
        if (!Fox.signedIn(this) || !Fox.available(this)) return;
        new Thread(() -> {
            JSONObject st = Fox.status(this);
            String q = Fox.quotaLine(st);
            if (!q.isEmpty()) idleQuota = Fox.quotaFa(q);
        }, "o76tv-status").start();
    }

    private String serverLabel(String id) {
        if (id == null || id.isEmpty() || "REC".equals(id)) return L.t("پیشنهادی (خودکار)");
        for (String l : Fox.servers(this).split("\n")) {
            String[] s = l.split("\\|", -1);
            if (s.length >= 4 && s[0].equals(id)) return place(s);
        }
        return id;
    }

    private static String place(String[] s) {
        String city = s[3].trim(), country = s[2].trim();
        return (country.isEmpty() ? s[1] : country) + (city.isEmpty() ? "" : " — " + city);
    }

    // ---------------- connect ----------------
    private void toggle() {
        int st = TvVpnService.state;
        if (st != TvVpnService.ST_OFF && st != TvVpnService.ST_ERROR) {
            startService(new Intent(this, TvVpnService.class).setAction(TvVpnService.ACTION_STOP));
            return;
        }
        if (!Fox.available(this)) { toast(L.t("هستهٔ Firefox روی این دستگاه نصب نیست")); return; }
        if (!Fox.signedIn(this)) { signInDialog(); return; }
        Intent prep;
        try {
            prep = VpnService.prepare(this);
        } catch (Exception e) {
            toast(L.t("این دستگاه اجازهٔ VPN نمی‌دهد: ") + e.getMessage());
            return;
        }
        if (prep != null) {
            try { startActivityForResult(prep, REQ_VPN); }
            catch (Exception e) { toast(L.t("صفحهٔ اجازهٔ VPN روی این تلویزیون پیدا نشد: ") + e.getMessage()); }
        } else startVpn();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN) {
            if (res == RESULT_OK) startVpn();
            else toast(L.t("اجازهٔ VPN داده نشده"));
        }
    }

    private void startVpn() {
        Intent i = new Intent(this, TvVpnService.class).setAction(TvVpnService.ACTION_CONNECT);
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    /** a changed location / transport applies at once: reconnect when a session is running */
    private void reconnectIfRunning() {
        int st = TvVpnService.state;
        if (st != TvVpnService.ST_OFF && st != TvVpnService.ST_ERROR) startVpn();
    }

    // ---------------- dialogs ----------------
    AlertDialog.Builder dlg(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title);
    }

    void showBig(AlertDialog d) {
        d.show();
        // bigger list rows / text for the 10-foot UI
        try {
            if (d.getListView() != null) {
                d.getListView().setLayoutDirection(L.dir());
            }
            for (int id : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
                if (d.getButton(id) != null) d.getButton(id).setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            }
        } catch (Exception ignored) { }
    }

    private void serverDialog() {
        final List<String> ids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        ids.add("REC");
        names.add(L.t("پیشنهادی (خودکار)"));
        for (String l : Fox.servers(this).split("\n")) {
            String[] s = l.split("\\|", -1);
            if (s.length < 4 || s[0].isEmpty()) continue;
            ids.add(s[0]);
            names.add(place(s));
        }
        int sel = Math.max(0, ids.indexOf(Fox.server(this)));
        AlertDialog d = dlg(L.t("مکان سرور"))
                .setSingleChoiceItems(names.toArray(new String[0]), sel, (di, w) -> {
                    di.dismiss();
                    if (!ids.get(w).equals(Fox.server(this))) {
                        Fox.setServer(this, ids.get(w));
                        refresh();
                        reconnectIfRunning();
                    }
                })
                .setNeutralButton(L.t("به‌روزرسانی فهرست"), (di, w) -> refreshServersBg(true))
                .setNegativeButton(L.t("بستن"), null)
                .create();
        showBig(d);
    }

    private void refreshServersBg(final boolean reopen) {
        if (busy || !Fox.available(this)) return;
        busy = true;
        if (reopen) toast(L.t("دریافت فهرست مکان‌ها…"));
        new Thread(() -> {
            String msg;
            boolean ok = false;
            try { msg = Fox.refreshServers(this) + L.t(" مکان دریافت شد"); ok = true; }
            catch (Exception e) { msg = L.t("خطا: ") + e.getMessage(); }
            busy = false;
            final String m = msg;
            final boolean fok = ok;
            runOnUiThread(() -> {
                if (reopen) { toast(m); if (fok && !isFinishing()) serverDialog(); }
                refresh();
            });
        }, "o76tv-servers").start();
    }

    private void transportDialog() {
        final String[] ts = {Fox.T_AUTO, Fox.T_H3, Fox.T_H2};
        String[] names = new String[ts.length];
        int sel = 0;
        for (int i = 0; i < ts.length; i++) {
            names[i] = Fox.transportLabel(ts[i]);
            if (ts[i].equals(Fox.transport(this))) sel = i;
        }
        showBig(dlg(L.t("انتقال")).setSingleChoiceItems(names, sel, (di, w) -> {
            di.dismiss();
            if (!ts[w].equals(Fox.transport(this))) {
                Fox.setTransport(this, ts[w]);
                refresh();
                reconnectIfRunning();
            }
        }).setNegativeButton(L.t("بستن"), null).create());
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        e.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        e.setTextColor(TXT);
        e.setHintTextColor(DIM);
        e.setPadding(dp(16), dp(12), dp(16), dp(12));
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, round(CARD_F, dp(10), dp(3), ACCENT));
        sl.addState(new int[]{}, round(CARD, dp(10), dp(2), Color.rgb(48, 58, 80)));
        e.setBackground(sl);
        return e;
    }

    LinearLayout box() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(28), dp(12), dp(28), dp(4));
        v.setLayoutDirection(L.dir());
        return v;
    }

    private void addSpaced(LinearLayout parent, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(v, lp);
    }

    private void signInDialog() {
        if (busy) { toast(L.t("صبر کنید…")); return; }
        LinearLayout v = box();
        TextView info = text(L.t("با حساب Firefox خودتان وارد شوید. رمز عبور فقط یک‌بار به هسته داده می‌شود و ذخیره نمی‌شود؛ فقط توکن ورود روی این دستگاه می‌ماند."), 17, DIM, false);
        v.addView(info);
        final EditText email = field(L.t("ایمیل"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        email.setText(Core.prefs(this).getString("lastEmail", ""));
        final EditText pass = field(L.t("رمز عبور"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        email.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        pass.setImeOptions(EditorInfo.IME_ACTION_DONE);
        addSpaced(v, email);
        addSpaced(v, pass);
        final AlertDialog d = dlg(L.t("ورود به Firefox")).setView(v)
                .setPositiveButton(L.t("ورود"), null)
                .setNegativeButton(L.t("لغو"), null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            String e = email.getText().toString().trim(), p = pass.getText().toString();
            if (e.isEmpty() || !e.contains("@") || p.isEmpty()) { toast(L.t("ایمیل و رمز عبور را وارد کنید")); return; }
            pass.setText(""); // never kept
            d.dismiss();
            doLogin(e, p);
        }));
        pass.setOnEditorActionListener((tv, a, ev) -> {
            if (a == EditorInfo.IME_ACTION_DONE || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                return true;
            }
            return false;
        });
        showBig(d);
        (email.getText().length() > 0 ? pass : email).requestFocus();
    }

    private AlertDialog progress;

    private void doLogin(final String email, String password) {
        busy = true;
        Core.prefs(this).edit().putString("lastEmail", email).apply(); // the e-mail only, for convenience
        final TextView pt = text(L.t("ورود…"), 20, TXT, false);
        LinearLayout v = box();
        v.addView(pt);
        progress = dlg(L.t("ورود به Firefox")).setView(v).setCancelable(false).create();
        progress.show();
        final String[] pw = {password};
        new Thread(() -> {
            String err = Fox.login(this, email, pw[0], new Fox.LoginUi() {
                @Override public String askCode(String method) {
                    return ask(L.t("کد تأیید"), L.t("کدی را که به ایمیل شما (یا برنامهٔ احراز هویت) فرستاده شد وارد کنید") + (method.isEmpty() ? "" : " (" + method + ")"), null);
                }
                @Override public String askCaptcha(File image) {
                    return ask(L.t("تصویر امنیتی"), L.t("نوشتهٔ داخل تصویر را وارد کنید"), image);
                }
                @Override public void status(String s) { runOnUiThread(() -> pt.setText(s)); }
            });
            pw[0] = null;
            busy = false;
            runOnUiThread(() -> {
                try { progress.dismiss(); } catch (Exception ignored) { }
                if (err == null) {
                    toast(L.t("ورود موفق"));
                    loadIdleStatus();
                } else {
                    showBig(dlg(L.t("ورود ناموفق")).setMessage(err).setPositiveButton(L.t("تلاش دوباره"), (a, b) -> signInDialog())
                            .setNegativeButton(L.t("بستن"), null).create());
                }
                refresh();
            });
        }, "o76tv-login").start();
    }

    /** blocking (worker thread): asks for a code or the CAPTCHA answer; null = cancelled */
    private String ask(final String title, final String msg, final File image) {
        final String[] out = {null};
        final CountDownLatch done = new CountDownLatch(1);
        runOnUiThread(() -> {
            LinearLayout v = box();
            v.addView(text(msg, 18, DIM, false));
            if (image != null) {
                ImageView iv = new ImageView(this);
                Bitmap bm = BitmapFactory.decodeFile(image.getAbsolutePath());
                if (bm != null) iv.setImageBitmap(bm);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setBackgroundColor(Color.WHITE);
                iv.setPadding(dp(8), dp(8), dp(8), dp(8));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170));
                lp.topMargin = dp(12);
                v.addView(iv, lp);
            }
            final EditText e = field(image != null ? L.t("پاسخ") : L.t("کد"),
                    image != null ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            : InputType.TYPE_CLASS_NUMBER);
            addSpaced(v, e);
            AlertDialog d = dlg(title).setView(v).setCancelable(false)
                    .setPositiveButton(L.t("تأیید"), (a, b) -> { out[0] = e.getText().toString(); done.countDown(); })
                    .setNegativeButton(L.t("لغو"), (a, b) -> done.countDown())
                    .create();
            showBig(d);
            e.requestFocus();
        });
        try { done.await(); } catch (InterruptedException ignored) { }
        String r = out[0];
        return r == null || r.trim().isEmpty() ? (r == null ? null : "") : r;
    }

    private void signOutDialog() {
        showBig(dlg(L.t("خروج از حساب"))
                .setMessage(L.t("توکن‌های ورود از این دستگاه پاک می‌شوند (خود حساب دست نمی‌خورد). ادامه می‌دهید؟") + "\n" + Fox.email(this))
                .setPositiveButton(L.t("خروج"), (a, b) -> {
                    if (TvVpnService.state != TvVpnService.ST_OFF && TvVpnService.state != TvVpnService.ST_ERROR)
                        startService(new Intent(this, TvVpnService.class).setAction(TvVpnService.ACTION_STOP));
                    new Thread(() -> {
                        Fox.logout(this);
                        idleQuota = "";
                        runOnUiThread(this::refresh);
                    }, "o76tv-logout").start();
                })
                .setNegativeButton(L.t("لغو"), null).create());
    }

    private void settingsDialog() {
        String[] items = {
                L.t("زبان: ") + L.NAMES[L.index()],
                L.t("بازیابی حساب از طریق رله‌ها: ") + (Fox.recovery(this) ? L.t("روشن") : L.t("خاموش")),
                L.t("بررسی خودکار به‌روزرسانی (روزی یک بار): ") + (Updater.autoCheck(this) ? L.t("روشن") : L.t("خاموش")),
                L.t("گزارش (لاگ)"),
                L.t("درباره و مجوزها"),
        };
        showBig(dlg(L.t("تنظیمات")).setItems(items, (di, w) -> {
            if (w == 0) languageDialog();
            else if (w == 1) {
                Fox.setRecovery(this, !Fox.recovery(this));
                toast(L.t("بازیابی حساب از طریق رله‌ها: ") + (Fox.recovery(this) ? L.t("روشن") : L.t("خاموش")));
            } else if (w == 2) {
                Updater.setAutoCheck(this, !Updater.autoCheck(this));
                toast(L.t("بررسی خودکار به‌روزرسانی (روزی یک بار): ") + (Updater.autoCheck(this) ? L.t("روشن") : L.t("خاموش")));
            } else if (w == 3) textDialog(L.t("گزارش (لاگ)"), TvApp.recent(120));
            else aboutDialog();
        }).setNegativeButton(L.t("بستن"), null).create());
    }

    private void languageDialog() {
        showBig(dlg(L.t("زبان")).setSingleChoiceItems(L.NAMES, L.index(), (di, w) -> {
            di.dismiss();
            if (!L.CODES[w].equals(L.lang())) {
                L.set(this, L.CODES[w]);
                recreate();
            }
        }).create());
    }

    private void aboutDialog() {
        String ver = Updater.ownName(this);
        ScrollView sv = new ScrollView(this);
        sv.setFocusable(true);
        LinearLayout v = box();
        v.setPadding(dp(32), dp(20), dp(32), dp(8));
        TextView name = text("076one TV", 30, TXT, true);
        name.setGravity(Gravity.CENTER);
        v.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView vt = text(L.t("نسخه ") + ver, 18, DIM, false);
        vt.setGravity(Gravity.CENTER);
        v.addView(vt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView dev = text("Developed by Vahid - 076one", 24, ACCENT, true);
        dev.setGravity(Gravity.CENTER);
        dev.setTextDirection(View.TEXT_DIRECTION_LTR);
        dev.setPadding(0, dp(14), 0, dp(14));
        v.addView(dev, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView desc = text(L.t("این برنامه فقط حالت Firefox را دارد: با حساب Firefox خودتان وارد می‌شود و از شبکهٔ پروکسی Firefox / Mozilla VPN استفاده می‌کند. هیچ حسابی ساخته نمی‌شود."), 18, TXT, false);
        v.addView(desc);
        TextView gh = text("github.com/076one/076one-tv", 20, TXT, true);
        gh.setGravity(Gravity.CENTER);
        gh.setTextDirection(View.TEXT_DIRECTION_LTR);
        gh.setPadding(0, dp(14), 0, dp(10));
        v.addView(gh, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tech = text("libfpn: Predator VPN core v" + Fox.VERSION + " (" + Fox.REPO + "), GPL-3.0-or-later.\n"
                + "o76core svpn: based on usque (MIT).\n"
                + "Not affiliated with or endorsed by Mozilla. Firefox is a trademark of the Mozilla Foundation.", 14, DIM, false);
        tech.setTextDirection(View.TEXT_DIRECTION_LTR);
        v.addView(tech);
        sv.addView(v);
        AlertDialog d = dlg(L.t("درباره")).setView(sv)
                .setPositiveButton(L.t("بررسی به‌روزرسانی"), (a, b) -> Updater.check(this, false))
                .setNeutralButton(L.t("مجوزها"), (a, b) -> licensesDialog())
                .setNegativeButton(L.t("بستن"), null).create();
        showBig(d);
        android.widget.Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos != null) pos.requestFocus();
    }

    private void licensesDialog() {
        final String[] files = {"NOTICE-firefox.txt", "predator-LICENSE.txt", "firefox-mode-libfpn-main.go.txt", "o76core-usque-LICENSE.txt"};
        final String[] names = {"Firefox mode notice (libfpn)", "Predator VPN core — GPL-3.0", "libfpn source (main.go, GPL-3.0)", "o76core / usque — MIT"};
        showBig(dlg(L.t("مجوزها")).setItems(names, (di, w) -> textDialog(names[w], asset("licenses/" + files[w])))
                .setNegativeButton(L.t("بستن"), null).create());
    }

    private String asset(String path) {
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "missing " + path;
        }
    }

    /** long text, scrollable with the D-pad */
    private void textDialog(String title, String body) {
        ScrollView sv = new ScrollView(this);
        sv.setFocusable(true);
        sv.setPadding(dp(24), dp(8), dp(24), dp(8));
        TextView t = text(body, 15, TXT, false);
        t.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        t.setTextIsSelectable(false);
        sv.addView(t);
        AlertDialog d = dlg(title).setView(sv).setNegativeButton(L.t("بستن"), null).create();
        showBig(d);
        sv.requestFocus();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
