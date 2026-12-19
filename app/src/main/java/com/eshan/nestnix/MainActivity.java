package com.eshan.nestnix;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Nestnix — Telegram cloud storage (premium light UI, original design).
 * Each "folder" is a private Telegram channel created by this app
 * (description marker below). API credentials are injected at build time
 * from GitHub Actions secrets TG_API_ID/TG_API_HASH (BuildConfig);
 * login is phone number + code only. Remote switch: switch.json in repo.
 */
public class MainActivity extends Activity {
    private static final String MARKER = "Nestnix folder";
    private static final int PICK_FILE = 42;
    private static final int PICK_TREE = 43;
    private static final int REQ_MEDIA = 44;
    private static final int REQ_NOTIFICATION = 45;
    private static final int REQ_CAMERA = 46;
    private static final int EDIT_PHOTO = 47;
    private static final int PICK_COVER = 48;
    private long pendingCoverChat = 0;
    private long oldestMessageId = 0;
    private String T(String x) { return Tr.t(this, x); }
    private long myId = 0;
    private String myPhone = "";
    private final Set<String> selected = new HashSet<>();
    private String dateFilter = "all";
    private final List<Uri> pendingShare = new ArrayList<>();
    private String L(String bn, String en) {
        return "en".equals(pref("lang", "bn")) ? en : bn;
    }

    // Premium palette (Light/Dark + accent, set from prefs in applyTheme)
    private static int INK = Color.parseColor("#101828");
    private static int MUTED = Color.parseColor("#667085");
    private static int BLUE = Color.parseColor("#1593E6"); // accent
    private static final int GREEN = Color.parseColor("#0E9F6E");
    private static final int ORANGE = Color.parseColor("#F97316");
    private static final int PURPLE = Color.parseColor("#7C5CFC");
    private static int DARK = Color.parseColor("#101828");
    private static int CARD_BG = Color.WHITE;
    private static int CHIP_BG = Color.parseColor("#EEF4FA");
    private static final int[] ACCENTS = {
            Color.parseColor("#1593E6"), Color.parseColor("#0E9F6E"),
            Color.parseColor("#7C5CFC"), Color.parseColor("#F97316"),
            Color.parseColor("#F45B8A")};
    private static final String[] ACCENT_NAMES = {"Blue", "Green", "Purple", "Orange", "Pink"};
    private boolean darkTheme = false;
    private LinearLayout navBar;
    private ScrollView scrollView;
    private static final int[] FOLDER_COLORS = {
            Color.parseColor("#101828"), Color.parseColor("#F45B8A"),
            Color.parseColor("#8A94A6"), Color.parseColor("#12B5A5"),
            Color.parseColor("#F59E0B"), Color.parseColor("#7C5CFC"),
            Color.parseColor("#1593E6"), Color.parseColor("#0E9F6E")};

    private SecureStore store;
    // Shared with AutoBackupService via TdClient — never create a second
    // TDLib client here (same database directory).
    private final TdClient.Listener tdListener = obj -> {
        if (obj instanceof TdApi.UpdateAuthorizationState)
            onAuth(((TdApi.UpdateAuthorizationState) obj).authorizationState);
        else if (obj instanceof TdApi.UpdateFile)
            onFileUpdate(((TdApi.UpdateFile) obj).file);
    };
    private boolean reloginAfterClose = false;
    private String pendingBackupSource = null; // toggle waiting on permission
    private boolean suppressToggleEvent = false;
    private TextView autoBackupStatus;
    private boolean settingsPollerRunning = false;
    private boolean settingsRunningShown = false;
    private LinearLayout root;
    private TextView status;
    private boolean ready = false;
    private String pendingPhone = "";
    private String myName = "";
    private String screen = "boot"; // home | folder | library | login

    static class Folder { long chatId; String title; int count = -1; long size = 0; }
    static class Item {
        long messageId; int fileId; String name; long size; int date;
        String kind; String emoji; long chatId; String folderTitle;
        int thumbFileId; int previewFileId; byte[] miniThumb; String mime; int duration;
    }
    private final List<Folder> folders = new ArrayList<>();
    private Folder currentFolder;
    private final List<Item> items = new ArrayList<>();      // current view
    private final List<Item> allItems = new ArrayList<>();   // across folders (loaded)
    private boolean statsLoaded = false;
    private final Set<Integer> downloading = new HashSet<>(); // export-to-Downloads
    private final java.util.Map<Integer, Item> offlineDownloading = new java.util.HashMap<>();
    private final java.util.Map<Integer, long[]> speedTrack = new java.util.HashMap<>();
    private final java.util.Map<Integer, java.util.List<ImageView>> thumbWaiters = new java.util.HashMap<>();
    private final java.util.Map<Integer, Bitmap> thumbCache = new java.util.HashMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SecureStore(this);
        applyTheme();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(32));
        scrollView = new ScrollView(this);
        scrollView.setBackground(gradient());
        scrollView.addView(root);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1));
        navBar = buildNavBar();
        navBar.setVisibility(View.GONE);
        outer.addView(navBar);
        setContentView(outer);
        captureShareIntent(getIntent());
        // Pull-to-refresh: pull down at the very top.
        final float[] pullY = {0};
        scrollView.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN)
                pullY[0] = e.getY();
            else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                    && scrollView.getScrollY() == 0
                    && e.getY() - pullY[0] > dp(110) && ready) {
                toast(L("🔄 Refresh হচ্ছে…", "🔄 Refreshing…"));
                loadFolders();
            }
            return false;
        });
        checkRemoteSwitch();
    }

    private GradientDrawable gradient() {
        int[] colors = darkTheme
                ? new int[]{Color.parseColor("#070D1A"), Color.parseColor("#0E1830"),
                        Color.parseColor("#171233"), Color.parseColor("#0B1220")}
                : new int[]{Color.parseColor("#DCEEFF"), Color.parseColor("#EEF4FB"),
                        Color.parseColor("#F7F3EC"), Color.parseColor("#FDF6EE")};
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
    }
    // ---------- Theme / preferences ----------
    private String pref(String k, String def) { return store.prefs().getString(k, def); }
    private void applyTheme() {
        darkTheme = "dark".equals(pref("theme", "light"));
        int ai = store.prefs().getInt("accent", 0);
        if (ai < 0 || ai >= ACCENTS.length) ai = 0;
        BLUE = ACCENTS[ai];
        if (darkTheme) {
            INK = Color.parseColor("#F2F6FC"); MUTED = Color.parseColor("#9AA7B8");
            CARD_BG = Color.parseColor("#1B2436"); CHIP_BG = Color.parseColor("#26334A");
            DARK = Color.parseColor("#0E1626");
        } else {
            INK = Color.parseColor("#101828"); MUTED = Color.parseColor("#667085");
            CARD_BG = Color.WHITE; CHIP_BG = Color.parseColor("#EEF4FA");
            DARK = Color.parseColor("#101828");
        }
        if (scrollView != null) scrollView.setBackground(gradient());
        if (navBar != null) { navBar.removeAllViews(); fillNavBar(navBar); }
    }
    private LinearLayout buildNavBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(12));
        fillNavBar(bar);
        return bar;
    }
    private void fillNavBar(LinearLayout bar) {
        bar.setBackground(rounded(darkTheme ? Color.parseColor("#0E1626")
                : Color.WHITE, 0));
        bar.setElevation(dp(14));
        bar.addView(navItem("🏠", L("Home", "Home"), "home",
                v -> { if (ready) showHome(); }));
        bar.addView(navItem("📁", L("Folder","Folder"), "folders",
                v -> { if (ready) showFolderTab(); }));
        bar.addView(navItem("🖼️", "Photos", "photos",
                v -> { if (ready) showPhotos(); }));
        bar.addView(navItem("👤", "Account", "settings",
                v -> { if (ready) renderSettings(); }));
    }
    private TextView navItem(String emoji, String label, String key,
                             View.OnClickListener l) {
        boolean sel = key.equals(screen)
                || ("folders".equals(key) && ("folder".equals(screen)
                        || "recycle".equals(screen) || "duplicates".equals(screen)
                        || "offline".equals(screen)))
                || ("settings".equals(key) && "transfers".equals(screen));
        TextView t = tv(emoji + "\n" + label, 12, sel ? BLUE : MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(dp(4), dp(2), dp(4), dp(2));
        t.setLayoutParams(p);
        if (sel) {
            GradientDrawable pill = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{withAlpha(BLUE, 36), withAlpha(BLUE, 18)});
            pill.setCornerRadius(dp(999));
            t.setBackground(pill);
        }
        pressAnim(t);
        t.setOnClickListener(l);
        return t;
    }
    private int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color),
                Color.blue(color));
    }
    /** Smooth press feedback: slight scale down, spring back. */
    private void pressAnim(View v) {
        v.setOnTouchListener((view, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN)
                view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
            else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                    || e.getAction() == android.view.MotionEvent.ACTION_CANCEL)
                view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
            return false;
        });
    }
    private void showNav(boolean show) {
        if (navBar != null) {
            navBar.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) { navBar.removeAllViews(); fillNavBar(navBar); }
        }
    }
    private boolean gridView() { return "grid".equals(pref("view", "grid")); }
    private void sortItems(List<Item> list) {
        String sort = pref("sort", "date");
        list.sort((a, b) -> {
            if ("name".equals(sort)) return a.name.compareToIgnoreCase(b.name);
            if ("size".equals(sort)) return Long.compare(b.size, a.size);
            return Integer.compare(b.date, a.date);
        });
    }
    private void sortFolders(List<Folder> list) {
        String sort = pref("sort", "date");
        if ("name".equals(sort)) list.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        else if ("size".equals(sort)) list.sort((a, b) -> Long.compare(b.size, a.size));
    }

    // ---------- Remote switch ----------
    private void checkRemoteSwitch() {
        screen = "login";
        loginHeader("এক মুহূর্ত…", "Nestnix চালু হচ্ছে…");
        new Thread(() -> {
            boolean enabled = !store.prefs().getBoolean("remote_disabled", false);
            String msg = store.prefs().getString("remote_message", "");
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                        "https://raw.githubusercontent.com/Eshanxx2/Nestnix/main/switch.json")
                        .openConnection();
                c.setConnectTimeout(6000); c.setReadTimeout(6000);
                StringBuilder sb = new StringBuilder();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[1024]; int n;
                    while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
                }
                String body = sb.toString().replaceAll("\\s+", "");
                if (body.contains("\"enabled\":false")) enabled = false;
                else if (body.contains("\"enabled\":true")) enabled = true;
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"message\":\"([^\"]*)\"").matcher(sb.toString());
                if (m.find()) msg = m.group(1);
            } catch (Exception ignored) { /* fail open / cached state */ }
            final boolean en = enabled; final String fm = msg;
            runOnUiThread(() -> {
                store.prefs().edit().putBoolean("remote_disabled", !en)
                        .putString("remote_message", fm).apply();
                if (!en) showDisabled(fm);
                else if (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isEmpty())
                    showSetupIncomplete();
                else { showConnecting(); startClient(); }
            });
        }).start();
    }

    private void showDisabled(String msg) {
        screen = "login";
        loginHeader("অ্যাপটি বন্ধ করা হয়েছে", msg == null || msg.isEmpty()
                ? "এই app-টা owner বন্ধ করে দিয়েছে।" : msg);
        root.addView(pillBtn("🔄 আবার চেক করো", BLUE, Color.WHITE, v -> checkRemoteSwitch()));
    }

    // ---------- UI helpers ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams lp(int w, int h, int top, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(0, dp(top), 0, dp(bottom));
        return p;
    }
    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp));
        return g;
    }
    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(T(s)); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    /** Big heading with a colored accent tail. */
    private TextView heading(String main, String accent, int accentColor) {
        TextView t = new TextView(this);
        main = T(main); accent = T(accent);
        SpannableString ss = new SpannableString(main + accent);
        ss.setSpan(new ForegroundColorSpan(accentColor), main.length(),
                main.length() + accent.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(ss); t.setTextSize(32); t.setTextColor(INK);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(-0.02f);
        t.setLineSpacing(0, 1.04f);
        t.setLayoutParams(lp(-1, -2, 10, 4));
        return t;
    }
    private TextView badge(String s) {
        TextView t = tv(s, 13, INK, true);
        GradientDrawable bg2 = rounded(CARD_BG, 999);
        bg2.setStroke(dp(1), darkTheme ? Color.parseColor("#26334A")
                : Color.parseColor("#E6EDF5"));
        t.setBackground(bg2);
        t.setPadding(dp(15), dp(8), dp(15), dp(8));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMargins(0, dp(6), 0, dp(6)); t.setLayoutParams(p);
        t.setElevation(dp(2));
        return t;
    }
    private LinearLayout card(int bg) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = rounded(bg, 28);
        g.setStroke(dp(1), darkTheme ? Color.parseColor("#26334A")
                : Color.parseColor("#E6EDF5"));
        c.setBackground(g);
        c.setPadding(dp(20), dp(18), dp(20), dp(18));
        c.setLayoutParams(lp(-1, -2, 7, 7));
        c.setElevation(dp(5));
        c.setAlpha(0f);
        c.setTranslationY(dp(10));
        c.animate().alpha(1f).translationY(0).setDuration(260).start();
        return c;
    }
    private TextView pillBtn(String s, int bg, int fg, View.OnClickListener l) {
        TextView b = tv(s, 16, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(bg, 999));
        b.setPadding(dp(18), dp(15), dp(18), dp(15));
        b.setLayoutParams(lp(-1, -2, 7, 7));
        b.setElevation(dp(3));
        pressAnim(b);
        b.setOnClickListener(l);
        return b;
    }
    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(T(hint)); e.setHintTextColor(MUTED); e.setTextColor(INK);
        e.setTextSize(16); e.setInputType(type);
        e.setBackground(rounded(CARD_BG, 999));
        e.setPadding(dp(20), dp(15), dp(20), dp(15));
        e.setLayoutParams(lp(-1, -2, 8, 8));
        e.setElevation(dp(2));
        return e;
    }
    private void setStatus(String s) {
        runOnUiThread(() -> { if (status != null) status.setText(T(s)); });
    }
    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, T(s), Toast.LENGTH_LONG).show());
    }
    private TextView statusView() {
        status = tv("", 13, BLUE, false);
        status.setLayoutParams(lp(-1, -2, 4, 4));
        return status;
    }

    // ---------- Login screens ----------
    private void loginHeader(String title, String sub) {
        showNav(false);
        root.removeAllViews();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER);
        top.addView(badge("🪺  Nestnix Cloud"));
        root.addView(top);
        TextView logo = tv("🪺", 72, INK, true);
        logo.setGravity(Gravity.CENTER);
        logo.setLayoutParams(lp(-1, -2, 26, 0));
        root.addView(logo);
        TextView name = tv("Nestnix", 42, INK, true);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        TextView tag = tv("তোমার নিজের Telegram, ", 16, MUTED, false);
        tag.setGravity(Gravity.CENTER);
        root.addView(tag);
        TextView h = heading("", "limitless cloud", BLUE);
        h.setGravity(Gravity.CENTER);
        root.addView(h);
        LinearLayout c = card(CARD_BG);
        c.addView(tv(title, 21, INK, true));
        if (title.contains("মুহূর্ত") || title.contains("Connecting")) {
            ProgressBar bar = new ProgressBar(this);
            bar.setLayoutParams(lp(-2, -2, 10, 4));
            c.addView(bar);
        }
        if (sub != null) {
            TextView s = tv(sub, 14, MUTED, false);
            s.setLayoutParams(lp(-1, -2, 6, 6));
            c.addView(s);
        }
        root.addView(c);
        root.addView(statusView());
    }

    private void showSetupIncomplete() {
        screen = "login";
        loginHeader("সেটআপ বাকি আছে",
                "অ্যাপের সেটআপ এখনো শেষ হয়নি। Owner-কে জানাও — "
                + "GitHub repo-র secret-এ TG_API_ID ও TG_API_HASH বসাতে হবে।");
    }
    private void showConnecting() {
        screen = "login";
        loginHeader("Connecting…", "Telegram-এ connect হচ্ছে…");
    }
    private void showPhone() {
        screen = "login";
        loginHeader("লগইন করো", "তোমার Telegram ফোন নম্বরটা দাও, কোড পাঠানো হবে।");
        EditText phone = input("01XXXXXXXXX", InputType.TYPE_CLASS_PHONE);
        phone.setTextSize(20);
        String p = !pendingPhone.isEmpty() ? pendingPhone : store.prefs().getString("phone", "");
        phone.setText(p.isEmpty() ? "+880" : p);
        phone.setSelection(phone.getText().length());
        root.addView(phone);
        root.addView(pillBtn("লগইন  →", DARK, Color.WHITE, v -> {
            pendingPhone = phone.getText().toString().trim();
            if (pendingPhone.length() < 11) { toast("সঠিক নম্বর দাও"); return; }
            store.prefs().edit().putString("phone", pendingPhone).apply();
            setStatus("কোড পাঠানো হচ্ছে…");
            send(new TdApi.SetAuthenticationPhoneNumber(pendingPhone, null), r -> {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
            });
        }));
    }
    private void showCode() {
        screen = "login";
        loginHeader("কোডটা দাও", "Telegram অ্যাপে আসা login code-টা এখানে বসাও।");
        EditText code = input("• • • • •", InputType.TYPE_CLASS_NUMBER);
        code.setGravity(Gravity.CENTER); code.setTextSize(28);
        root.addView(code);
        root.addView(pillBtn("যাচাই করো  ✓", DARK, Color.WHITE, v -> {
            setStatus("যাচাই হচ্ছে…");
            send(new TdApi.CheckAuthenticationCode(code.getText().toString().trim()), r -> {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
            });
        }));
    }
    private void showPassword() {
        screen = "login";
        loginHeader("পাসওয়ার্ড দাও", "তোমার Telegram two-step verification password-টা দাও।");
        EditText pw = input("Password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(pw);
        root.addView(pillBtn("Unlock  →", DARK, Color.WHITE, v ->
            send(new TdApi.CheckAuthenticationPassword(pw.getText().toString()), r -> {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
            })));
    }
    private void resetSetup() {
        AutoBackup.requestCancel();
        reloginAfterClose = true;
        TdClient.send(new TdApi.LogOut(), r -> {});
        ready = false; pendingPhone = ""; myName = "";
        folders.clear(); allItems.clear(); statsLoaded = false;
        showConnecting();
        setStatus("Logout হচ্ছে…");
        // onAuth(AuthorizationStateClosed) restarts a fresh shared client,
        // which then asks for the phone number again.
    }

    // ---------- TDLib ----------
    private interface Cb { void on(TdApi.Object r); }
    private void send(TdApi.Function<?> f, Cb cb) {
        boolean sent = TdClient.send(f, r -> runOnUiThread(() -> cb.on(r)),
                e -> runOnUiThread(() -> setStatus("Error: " + e.getMessage())));
        if (!sent) toast("Not connected yet");
    }
    private void startClient() {
        TdClient.addListener(tdListener);
        if (TdClient.ensureStarted() == null) {
            setStatus("TDLib load failed: " + TdClient.loadError());
            return;
        }
        // If the backup service already created/authorized the shared
        // client, jump straight to the current state.
        TdApi.AuthorizationState s = TdClient.authState();
        if (s != null) onAuth(s);
        else send(new TdApi.GetAuthorizationState(), r -> {
            if (r instanceof TdApi.AuthorizationState) onAuth((TdApi.AuthorizationState) r);
        });
    }
    @Override protected void onResume() {
        super.onResume();
        if (LockActivity.lockOn(this) && !LockActivity.unlockedThisProcess)
            startActivity(new Intent(this, LockActivity.class));
    }
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        captureShareIntent(i);
        if (ready && !pendingShare.isEmpty()) offerShareUpload();
    }
    private void captureShareIntent(Intent i) {
        if (i == null) return;
        try {
            if (Intent.ACTION_SEND.equals(i.getAction())) {
                Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) pendingShare.add(u);
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
                ArrayList<Uri> us = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (us != null) pendingShare.addAll(us);
            }
        } catch (Exception ignored) {}
    }
    private void offerShareUpload() {
        List<Folder> visible = visibleFolders();
        if (visible.isEmpty() || pendingShare.isEmpty()) return;
        String[] names = new String[visible.size()];
        for (int i = 0; i < visible.size(); i++) names[i] = visible.get(i).title;
        new AlertDialog.Builder(this)
                .setTitle(L("Share করা " + pendingShare.size() + " file কোন folder-এ রাখবে?",
                        "Save " + pendingShare.size() + " shared file(s) to which folder?"))
                .setItems(names, (d, w) -> {
                    Folder target = visible.get(w);
                    List<Uri> uris = new ArrayList<>(pendingShare);
                    pendingShare.clear();
                    for (Uri u : uris) uploadUri(target, u);
                })
                .setNegativeButton(T("Cancel"), (d, w) -> pendingShare.clear())
                .show();
    }
    @Override protected void onDestroy() {
        TdClient.removeListener(tdListener);
        super.onDestroy();
    }
    private void onAuth(TdApi.AuthorizationState s) {
        runOnUiThread(() -> {
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                boolean sent = TdClient.handleWaitParameters(this, r ->
                        runOnUiThread(() -> setStatus(
                                "Error: " + ((TdApi.Error) r).message)));
                if (!sent) showSetupIncomplete();
            } else if (s instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
                if (!pendingPhone.isEmpty()) {
                    showConnecting(); setStatus("কোড পাঠানো হচ্ছে…");
                    send(new TdApi.SetAuthenticationPhoneNumber(pendingPhone, null), r -> {
                        if (r instanceof TdApi.Error) { showPhone(); setStatus("Error: " + ((TdApi.Error) r).message); }
                    });
                } else showPhone();
            } else if (s instanceof TdApi.AuthorizationStateWaitCode) {
                showCode();
            } else if (s instanceof TdApi.AuthorizationStateWaitPassword) {
                showPassword();
            } else if (s instanceof TdApi.AuthorizationStateReady) {
                if (ready) return; // duplicate state delivery
                ready = true;
                send(new TdApi.GetMe(), r -> {
                    if (r instanceof TdApi.User) {
                        TdApi.User u = (TdApi.User) r;
                        myName = u.firstName == null ? "" : u.firstName;
                        myId = u.id;
                        myPhone = u.phoneNumber == null ? "" : u.phoneNumber;
                        if (!pendingShare.isEmpty()) offerShareUpload();
                        if ("home".equals(screen)) renderHome();
                    }
                });
                showHome();
                // App-open backup scan (once per process, Wi-Fi rule inside).
                AutoBackup.maybeStartOnOpen(this);
            } else if (s instanceof TdApi.AuthorizationStateClosed) {
                ready = false;
                if (reloginAfterClose) {
                    reloginAfterClose = false;
                    startClient(); // fresh shared client -> phone login again
                }
            } else {
                showConnecting();
                setStatus("State: " + s.getClass().getSimpleName());
            }
        });
    }

    // ---------- Home ----------
    private String greeting() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (h < 12) return "শুভ সকাল";
        if (h < 17) return "শুভ দুপুর";
        if (h < 20) return "শুভ সন্ধ্যা";
        return "শুভ রাত্রি";
    }
    private void showHome() {
        screen = "home";
        currentFolder = null;
        renderHome();
        loadFolders();
    }
    private long totalSize() { long t = 0; for (Item i : allItems) t += i.size; return t; }

    private void renderHome() {
        if (!"home".equals(screen)) return;
        showNav(true);
        root.removeAllViews();
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(badge("🏠  Home"));
        View topSpace = new View(this);
        topSpace.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1));
        topRow.addView(topSpace);
        TextView gear = tv("⚙️", 20, INK, true);
        gear.setBackground(rounded(CARD_BG, 999));
        gear.setPadding(dp(13), dp(8), dp(13), dp(8));
        gear.setElevation(dp(2));
        gear.setOnClickListener(v -> renderSettings());
        topRow.addView(gear);
        root.addView(topRow);
        root.addView(heading(L("Hello, ","Hello, ") + (myName.isEmpty()?"Nestnix":myName) + "\n", L("তোমার Telegram drive","Your Telegram drive"), GREEN));
        TextView sub = tv("Search, upload আর যেকোনো file খোলো সেকেন্ডেই।", 14, MUTED, false);
        root.addView(sub);
        root.addView(statusView());

        LinearLayout greet = card(CARD_BG);
        greet.addView(tv(greeting(), 13, MUTED, false));
        greet.addView(tv(myName.isEmpty() ? "Nestnix" : myName, 24, INK, true));
        EditText search = input("🔍  Search files, photos…", InputType.TYPE_CLASS_TEXT);
        greet.addView(search);
        search.setOnEditorActionListener((v, a, e) -> {
            showLibrary("search", "🔍 Search: " + search.getText().toString().trim(),
                    search.getText().toString().trim());
            return true;
        });

        // Gradient storage card
        LinearLayout dark = card(DARK);
        GradientDrawable sg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                darkTheme
                        ? new int[]{Color.parseColor("#1B2A4A"),
                                Color.parseColor("#2B1E5C"),
                                Color.parseColor("#0E3A5C")}
                        : new int[]{Color.parseColor("#123A6D"),
                                Color.parseColor("#3B2E8F"),
                                Color.parseColor("#0E7FB8")});
        sg.setCornerRadius(dp(28));
        dark.setBackground(sg);
        dark.setElevation(dp(9));
        LinearLayout darkTop = new LinearLayout(this);
        darkTop.setOrientation(LinearLayout.HORIZONTAL);
        TextView usedLbl = tv("🪺 Nestnix-এ ব্যবহৃত", 14, Color.parseColor("#C7D2E0"), true);
        usedLbl.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        darkTop.addView(usedLbl);
        TextView pro = tv("CLOUD", 11, Color.WHITE, true);
        pro.setBackground(rounded(Color.parseColor("#2A3648"), 999));
        pro.setPadding(dp(10), dp(4), dp(10), dp(4));
        darkTop.addView(pro);
        dark.addView(darkTop);
        TextView bigSize = tv(statsLoaded ? humanSize(totalSize()) : "—", 44, Color.WHITE, true);
        bigSize.setLetterSpacing(-0.03f);
        dark.addView(bigSize);
        dark.addView(tv(statsLoaded
                ? allItems.size() + " files • " + visibleFolders().size() + " folders"
                : "হিসাব লোড হচ্ছে…", 14, Color.parseColor("#C7D2E0"), false));
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setLayoutParams(lp(-1, -2, 12, 2));
        TextView up = pillBtn("⬆  Upload", Color.WHITE, INK, v -> uploadFromHome());
        up.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView fo = pillBtn("📁  Folder", Color.parseColor("#2A3648"), Color.WHITE,
                v -> promptNewFolder());
        LinearLayout.LayoutParams foLp = new LinearLayout.LayoutParams(0, -2, 1);
        foLp.setMargins(dp(10), dp(8), 0, dp(8));
        fo.setLayoutParams(foLp);
        btnRow.addView(up); btnRow.addView(fo);
        dark.addView(btnRow);
        greet.addView(dark);
        root.addView(greet);
        // Photos / Videos / Other breakdown
        {
            long ph=0, vi=0, ot=0;
            for (Item i : allItems) {
                if ("photo".equals(i.kind)) ph += i.size;
                else if ("video".equals(i.kind)) vi += i.size;
                else ot += i.size;
            }
            LinearLayout br = new LinearLayout(this);
            br.setOrientation(LinearLayout.HORIZONTAL);
            br.addView(breakCard("🖼️ Photos", ph, GREEN, v -> showPhotos()));
            br.addView(breakCard("🎬 Videos", vi, PURPLE,
                    v -> showLibrary("video", "🎬 Videos", "")));
            br.addView(breakCard("📄 Other", ot, ORANGE,
                    v -> showLibrary("doc", "📄 Documents", "")));
            root.addView(br);
        }

        // Folders grid
        LinearLayout fh = new LinearLayout(this);
        fh.setOrientation(LinearLayout.HORIZONTAL);
        fh.setLayoutParams(lp(-1, -2, 14, 4));
        TextView ft = tv("Folders", 20, INK, true);
        ft.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        fh.addView(ft);
        List<Folder> visible = visibleFolders();
        sortFolders(visible);
        fh.addView(tv(String.valueOf(visible.size()), 16, MUTED, true));
        root.addView(fh);
        if (visible.isEmpty()) {
            LinearLayout empty = card(CARD_BG);
            empty.addView(tv("এখনো কোনো folder নেই।", 15, INK, true));
            empty.addView(tv("উপরে Folder বাটনে চাপ দিয়ে প্রথম folder বানাও — "
                    + "প্রতিটা folder তোমার নিজের private Telegram channel।", 13, MUTED, false));
            root.addView(empty);
        }
        if (gridView()) {
            for (int i = 0; i < visible.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.addView(folderCard(visible.get(i), i));
                if (i + 1 < visible.size()) row.addView(folderCard(visible.get(i + 1), i + 1));
                else {
                    View spacer = new View(this);
                    spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1));
                    row.addView(spacer);
                }
                root.addView(row);
            }
        } else {
            for (int i = 0; i < visible.size(); i++) {
                Folder f = visible.get(i);
                LinearLayout row = card(CARD_BG);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView icon = tv("📁", 22, Color.WHITE, true);
                icon.setGravity(Gravity.CENTER);
                icon.setBackground(rounded(folderColor(f, i), 14));
                icon.setPadding(dp(12), dp(9), dp(12), dp(9));
                row.addView(icon);
                LinearLayout t = new LinearLayout(this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setPadding(dp(14), 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                t.addView(tv(f.title, 16, INK, true));
                t.addView(tv((f.count < 0 ? "লোড হচ্ছে…" : f.count + " files")
                        + (f.size > 0 ? " • " + humanSize(f.size) : ""), 12, MUTED, false));
                row.addView(t);
                row.addView(tv("›", 24, MUTED, true));
                row.setOnClickListener(v -> openFolderGated(f));
                row.setOnLongClickListener(v -> { folderMenu(f); return true; });
                root.addView(row);
            }
        }

        // Recent files
        if (statsLoaded && !allItems.isEmpty()) {
            TextView recT = tv("🕒 Recent files", 20, INK, true);
            recT.setLayoutParams(lp(-1, -2, 16, 4));
            root.addView(recT);
            List<Item> recent = new ArrayList<>(allItems);
            recent.sort((a, b) -> Integer.compare(b.date, a.date));
            LinearLayout rec = card(CARD_BG);
            int n = Math.min(5, recent.size());
            for (int i = 0; i < n; i++) {
                Item it = recent.get(i);
                LinearLayout rr = new LinearLayout(this);
                rr.setOrientation(LinearLayout.HORIZONTAL);
                rr.setGravity(Gravity.CENTER_VERTICAL);
                rr.setPadding(0, dp(6), 0, dp(6));
                rr.addView(thumbView(it, false));
                LinearLayout rt = new LinearLayout(this);
                rt.setOrientation(LinearLayout.VERTICAL);
                rt.setPadding(dp(14), 0, 0, 0);
                rt.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                TextView rn = tv(it.name, 15, INK, true); rn.setMaxLines(1);
                rt.addView(rn);
                rt.addView(tv(humanSize(it.size) + " • 📁 " + it.folderTitle,
                        12, MUTED, false));
                rr.addView(rt);
                rr.addView(tv("›", 24, MUTED, true));
                rr.setOnClickListener(v -> openItem(it, recent));
                rec.addView(rr);
                if (i < n - 1) rec.addView(divider());
            }
            root.addView(rec);
        }

        // Library
        TextView libT = tv("Library", 20, INK, true);
        libT.setLayoutParams(lp(-1, -2, 16, 4));
        root.addView(libT);
        LinearLayout lib = card(CARD_BG);
        lib.addView(libraryRow("🖼️", "Photos & videos", "সব folder থেকে",
                v -> showLibrary("media", "🖼️ Photos & videos", "")));
        lib.addView(divider());
        lib.addView(libraryRow("🎵", "Music", "গান ও audio",
                v -> showLibrary("audio", "🎵 Music", "")));
        lib.addView(divider());
        lib.addView(libraryRow("📄", "Documents", "সব document",
                v -> showLibrary("doc", "📄 Documents", "")));
        lib.addView(divider());
        lib.addView(libraryRow("⭐", "Starred", "file-এ long-press করে star দাও",
                v -> showLibrary("starred", "⭐ Starred", "")));
        lib.addView(divider());
        java.util.List<OfflineStore.Entry> off = OfflineStore.list(this);
        lib.addView(libraryRow("⬇", "Offline files",
                off.size() + " files • " + humanSize(OfflineStore.totalSize(this))
                        + " • শুধু app-এর ভেতরে, gallery-তে নেই",
                v -> showOffline()));
        root.addView(lib);

        // Private vault row
        LinearLayout vault = card(CARD_BG);
        vault.setOrientation(LinearLayout.HORIZONTAL);
        vault.setGravity(Gravity.CENTER_VERTICAL);
        TextView lock = tv("🔒", 20, INK, true);
        lock.setBackground(rounded(DARK, 16));
        lock.setPadding(dp(12), dp(10), dp(12), dp(10));
        vault.addView(lock);
        LinearLayout vt = new LinearLayout(this);
        vt.setOrientation(LinearLayout.VERTICAL);
        vt.setPadding(dp(14), 0, 0, 0);
        vt.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        vt.addView(tv("Private Vault", 16, INK, true));
        vt.addView(tv("PIN দিয়ে lock করা • long-press = PIN বদলাও", 12, GREEN, false));
        vault.addView(vt);
        vault.addView(tv("›", 24, MUTED, true));
        vault.setOnClickListener(v -> openVault());
        vault.setOnLongClickListener(v -> { changeVaultPin(); return true; });
        root.addView(vault);

        // By type / storage
        root.addView(heading("Storage\n", "by type", BLUE));
        root.addView(byTypeCard());

        root.addView(pillBtn("🔄 Refresh", CARD_BG, INK, v -> loadFolders()));
        root.addView(pillBtn("Logout / লগআউট", CHIP_BG, MUTED, v -> resetSetup()));
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(darkTheme ? Color.parseColor("#2A3850") : Color.parseColor("#EAEEF3"));
        d.setLayoutParams(lp(-1, dp(1), 6, 6));
        return d;
    }
    private LinearLayout folderCard(Folder f, int idx) {
        LinearLayout c = card(CARD_BG);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(idx % 2 == 0 ? 0 : dp(6), dp(6), idx % 2 == 0 ? dp(6) : 0, dp(6));
        c.setLayoutParams(p);
        File cover = coverFile(f.chatId);
        if (cover.exists()) {
            ImageView banner = new ImageView(this);
            banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap cb = decodeSampledFile(cover.getAbsolutePath(), 800);
            if (cb != null) banner.setImageBitmap(cb);
            banner.setBackground(rounded(folderColor(f, idx), 16));
            banner.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(92)));
            c.addView(banner);
        }
        TextView icon = tv(folderEmoji(f), 30, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(rounded(folderColor(f, idx), 16));
        icon.setPadding(dp(6), dp(10), dp(6), dp(10));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(64), -2);
        icon.setLayoutParams(ip);
        c.addView(icon);
        TextView name = tv(f.title, 16, INK, true);
        name.setMaxLines(1);
        name.setLayoutParams(lp(-1, -2, 10, 0));
        c.addView(name);
        c.addView(tv(f.count < 0 ? L("লোড হচ্ছে…","Loading…") : f.count + " files", 12, MUTED, false));
        c.setOnClickListener(v -> openFolderGated(f));
        c.setOnLongClickListener(v -> { folderMenu(f); return true; });
        return c;
    }
    private int folderColor(Folder f, int idx) {
        int c = store.prefs().getInt("foldercolor_" + f.chatId, 0);
        return c != 0 ? c : FOLDER_COLORS[Math.abs(idx) % FOLDER_COLORS.length];
    }
    private String folderEmoji(Folder f) {
        if (f.chatId == savedMessagesId()) return "🔖";
        if (store.prefs().getString("folderpin_" + f.chatId, null) != null) return "🔐";
        return "📁";
    }
    private long savedMessagesId() { return store.prefs().getLong("saved_chat_id", -1); }
    private TextView breakCard(String label, long size, int color, View.OnClickListener l) {
        TextView t = tv(label + "\n" + (statsLoaded ? humanSize(size) : "—"), 14, INK, true);
        t.setBackground(rounded(CARD_BG, 20));
        t.setPadding(dp(14), dp(14), dp(8), dp(14));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1);
        lp2.setMargins(dp(4), dp(6), dp(4), dp(6));
        t.setLayoutParams(lp2);
        t.setElevation(dp(2));
        t.setOnClickListener(l);
        return t;
    }
    private LinearLayout libraryRow(String emoji, String title, String sub,
                                    View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView chip = tv(emoji, 18, INK, false);
        chip.setBackground(rounded(CHIP_BG, 14));
        chip.setPadding(dp(11), dp(9), dp(11), dp(9));
        row.addView(chip);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(14), 0, 0, 0);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        t.addView(tv(title, 16, INK, true));
        t.addView(tv(sub, 12, MUTED, false));
        row.addView(t);
        row.addView(tv("›", 24, MUTED, true));
        row.setOnClickListener(l);
        return row;
    }
    private LinearLayout byTypeCard() {
        LinearLayout c = card(CARD_BG);
        String[] kinds = {"photo", "video", "audio", "doc"};
        String[] labels = {"Photos", "Videos", "Audio", "Documents"};
        String[] emojis = {"🖼️", "🎬", "🎵", "📄"};
        int[] colors = {GREEN, PURPLE, ORANGE, BLUE};
        long[] sizes = new long[4]; int[] counts = new int[4];
        for (Item i : allItems)
            for (int k = 0; k < 4; k++)
                if (kinds[k].equals(i.kind)) { sizes[k] += i.size; counts[k]++; }
        long total = Math.max(1, totalSize());
        // Segmented bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setLayoutParams(lp(-1, dp(12), 4, 12));
        boolean any = false;
        for (int k = 0; k < 4; k++) {
            if (sizes[k] == 0) continue;
            any = true;
            View seg = new View(this);
            seg.setBackground(rounded(colors[k], 999));
            seg.setLayoutParams(new LinearLayout.LayoutParams(0, dp(12),
                    Math.max(1f, sizes[k] * 100f / total)));
            bar.addView(seg);
        }
        if (!any) {
            View seg = new View(this);
            seg.setBackground(rounded(CHIP_BG, 999));
            seg.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(12)));
            bar.addView(seg);
        }
        c.addView(bar);
        for (int k = 0; k < 4; k++) {
            final int kk = k;
            LinearLayout row = libraryRow(emojis[k], labels[k],
                    statsLoaded ? counts[k] + " files • " + (sizes[k] * 100 / total) + "%"
                            : "লোড হচ্ছে…",
                    v -> showLibrary(kinds[kk], emojis[kk] + " " + labels[kk], ""));
            TextView sz = tv(statsLoaded ? humanSize(sizes[k]) : "—", 15, INK, true);
            row.addView(sz, row.getChildCount() - 1);
            c.addView(row);
            if (k < 3) c.addView(divider());
        }
        return c;
    }

    private void promptNewFolder() {
        EditText name = input("Folder name", InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle(T("নতুন Folder")).setView(name)
                .setPositiveButton(T("Create"), (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (n.toLowerCase(Locale.ROOT).contains("vault")) {
                        toast("Vault-এর জন্য নিচের Private Vault row ব্যবহার করো");
                    } else createFolder(n);
                })
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void uploadFromHome() {
        List<Folder> visible = visibleFolders();
        if (visible.isEmpty()) { toast("আগে একটা folder বানাও"); return; }
        String[] names = new String[visible.size()];
        for (int i = 0; i < visible.size(); i++) names[i] = visible.get(i).title;
        new AlertDialog.Builder(this).setTitle(T("কোন folder-এ upload করবে?"))
                .setItems(names, (d, w) -> {
                    currentFolder = visible.get(w);
                    pickFile();
                }).show();
    }
    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, PICK_FILE);
    }
    // ---------- Private Vault (PIN lock) ----------
    // The vault folder is hidden from the folder grid, Library, search,
    // storage-by-type and the Home upload picker; it only opens from the
    // Private Vault row after the PIN. The PIN itself is never stored:
    // a salted SHA-256 hash lives in SecureStore (AndroidKeyStore-encrypted).
    // Honest limit: this locks the app UI only — the private channel is
    // still visible inside the Telegram app itself.
    private boolean isVault(Folder f) {
        // Auto Backup channels stay visible even if a chosen folder's name
        // happens to contain "vault".
        return !f.title.startsWith("Nestnix Backup")
                && f.title.toLowerCase(Locale.ROOT).contains("vault");
    }
    private List<Folder> visibleFolders() {
        List<Folder> out = new ArrayList<>();
        for (Folder f : folders) if (!isVault(f)) out.add(f);
        return out;
    }
    private Folder vaultFolder() {
        for (Folder f : folders) if (isVault(f)) return f;
        return null;
    }
    private boolean vaultPinSet() {
        return store.get("vault_pin") != null;
    }
    private String pinHash(String salt, String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest((salt + ":" + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }
    private boolean vaultPinMatches(String pin) {
        String saved = store.get("vault_pin");
        if (saved == null) return false;
        int sep = saved.indexOf(':');
        if (sep < 0) return false;
        String expected = saved.substring(sep + 1);
        String actual = pinHash(saved.substring(0, sep), pin);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
    private EditText pinInput(String hint) {
        EditText e = input(hint, InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(6)});
        return e;
    }
    private boolean validPin(String pin) {
        return pin.length() >= 4 && pin.length() <= 6
                && pin.chars().allMatch(Character::isDigit);
    }
    private void setVaultPin(Runnable after) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText first = pinInput("নতুন PIN (4–6 সংখ্যা)");
        EditText again = pinInput("আবার একই PIN");
        box.addView(first); box.addView(again);
        new AlertDialog.Builder(this).setTitle(T("🔒 Vault PIN বসাও"))
                .setMessage(T("এই PIN ছাড়া Vault খুলবে না। PIN ভুলে গেলে app থেকে")
                        + " ফেরত পাওয়া যাবে না — মনে রেখো।")
                .setView(box)
                .setPositiveButton(T("বসাও"), (d, w) -> {
                    String a = first.getText().toString().trim();
                    String b = again.getText().toString().trim();
                    if (!validPin(a)) { toast("PIN 4–6টা সংখ্যা হতে হবে"); return; }
                    if (!a.equals(b)) { toast("দুই PIN মিলল না, আবার চেষ্টা করো"); return; }
                    byte[] saltBytes = new byte[16];
                    new SecureRandom().nextBytes(saltBytes);
                    StringBuilder salt = new StringBuilder();
                    for (byte x : saltBytes) salt.append(String.format(Locale.US, "%02x", x));
                    store.put("vault_pin", salt + ":" + pinHash(salt.toString(), a));
                    toast("Vault PIN বসানো হয়েছে 🔒");
                    if (after != null) after.run();
                })
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void askVaultPin(Runnable after) {
        EditText pin = pinInput("Vault PIN");
        new AlertDialog.Builder(this).setTitle(T("🔒 Private Vault"))
                .setMessage(T("Vault খুলতে PIN দাও।"))
                .setView(pin)
                .setPositiveButton(T("খোলো"), (d, w) -> {
                    if (vaultPinMatches(pin.getText().toString().trim())) after.run();
                    else toast("ভুল PIN ❌");
                })
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void changeVaultPin() {
        if (!vaultPinSet()) { setVaultPin(null); return; }
        askVaultPin(() -> setVaultPin(null));
    }
    private void openVault() {
        Runnable enter = () -> {
            Folder v = vaultFolder();
            if (v != null) { openFolder(v); return; }
            new AlertDialog.Builder(this).setTitle(T("🔒 Private Vault"))
                    .setMessage(T("Vault-এর জন্য আলাদা একটা private folder বানানো হবে।"))
                    .setPositiveButton(T("বানাও"), (d, w) -> createFolder("Private Vault"))
                    .setNegativeButton(T("Cancel"), null).show();
        };
        if (vaultPinSet()) askVaultPin(enter);
        else setVaultPin(enter);
    }

    // ---------- Settings ----------
    private LinearLayout optionRow(String title, String value, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        TextView t = tv(title, 16, INK, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(t);
        row.addView(tv(value + "  ›", 14, BLUE, true));
        row.setOnClickListener(l);
        return row;
    }
    private void chooseOption(String title, String[] labels, String[] values,
                              String prefKey, Runnable after) {
        new AlertDialog.Builder(this).setTitle(title).setItems(labels, (d, w) -> {
            store.prefs().edit().putString(prefKey, values[w]).apply();
            applyTheme();
            if (after != null) after.run();
        }).show();
    }
    private void renderSettings() {
        screen = "settings";
        showNav(true);
        root.removeAllViews();
        root.addView(badge("👤  Account"));
        root.addView(heading("Account\n", L("তোমার মতো করে সাজাও", "Make it yours"), BLUE));
        LinearLayout profile = card(CARD_BG);
        profile.addView(tv(myName.isEmpty() ? "Nestnix" : myName, 20, INK, true));
        profile.addView(tv(myPhone.isEmpty() ? "" : "+" + myPhone.replace("+", ""),
                14, MUTED, false));
        root.addView(profile);
        root.addView(statusView());
        LinearLayout c = card(CARD_BG);
        c.addView(optionRow("🌙 Theme", darkTheme ? "Dark" : "Light", v ->
                chooseOption("Theme", new String[]{"☀️ Light", "🌙 Dark"},
                        new String[]{"light", "dark"}, "theme", this::renderSettings)));
        c.addView(divider());
        // Accent colors
        LinearLayout accRow = new LinearLayout(this);
        accRow.setOrientation(LinearLayout.HORIZONTAL);
        accRow.setGravity(Gravity.CENTER_VERTICAL);
        accRow.setPadding(0, dp(10), 0, dp(10));
        TextView accT = tv("🎨 Accent color", 16, INK, true);
        accT.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        accRow.addView(accT);
        int curAccent = store.prefs().getInt("accent", 0);
        for (int i = 0; i < ACCENTS.length; i++) {
            final int ai = i;
            TextView dot = tv(i == curAccent ? "✓" : "●", 15, Color.WHITE, true);
            dot.setGravity(Gravity.CENTER);
            dot.setBackground(rounded(ACCENTS[i], 999));
            dot.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
            ((LinearLayout.LayoutParams) dot.getLayoutParams()).setMargins(dp(4), 0, 0, 0);
            dot.setOnClickListener(v -> {
                store.prefs().edit().putInt("accent", ai).apply();
                applyTheme();
                renderSettings();
                toast("Accent: " + ACCENT_NAMES[ai]);
            });
            accRow.addView(dot);
        }
        c.addView(accRow);
        c.addView(divider());
        c.addView(optionRow("🧩 View", gridView() ? "Grid" : "List", v ->
                chooseOption("View", new String[]{"🧩 Grid", "☰ List"},
                        new String[]{"grid", "list"}, "view", this::renderSettings)));
        c.addView(divider());
        String sort = pref("sort", "date");
        c.addView(optionRow("↕️ Sort by",
                "name".equals(sort) ? "Name" : "size".equals(sort) ? "Size" : "Date", v ->
                chooseOption("Sort by", new String[]{"🕒 Date (new first)", "🔤 Name", "📦 Size (big first)"},
                        new String[]{"date", "name", "size"}, "sort", this::renderSettings)));
        c.addView(divider());
        c.addView(optionRow("🌐 Language / ভাষা",
                "en".equals(pref("lang", "bn")) ? "English" : "বাংলা", v ->
                chooseOption("Language", new String[]{"বাংলা", "English"},
                        new String[]{"bn", "en"}, "lang", () -> {
                            applyTheme(); renderSettings();
                        })));
        c.addView(divider());
        c.addView(optionRow("⚡ Parallel transfers",
                String.valueOf(store.prefs().getInt("parallel", 3)) + " at once", v ->
                new AlertDialog.Builder(this).setTitle(T("⚡ Parallel transfers"))
                        .setMessage(T("একসাথে কয়টা file upload/download হবে। ")
                                + "বেশি দিলে মোট speed বাড়তে পারে, তবে Telegram "
                                + "server-এর limit-এর বেশি হবে না।")
                        .setItems(new String[]{"1", "2", "3", "4"}, (d, w) -> {
                            store.prefs().edit().putInt("parallel", w + 1).apply();
                            AutoBackup.prefs(this).edit().putInt("parallel", w + 1).apply();
                            renderSettings();
                        }).show()));
        c.addView(divider());
        c.addView(optionRow("🖼️ Gallery columns",
                String.valueOf(store.prefs().getInt("columns", 2)), v ->
                new AlertDialog.Builder(this).setTitle(T("Gallery columns"))
                        .setItems(new String[]{"2", "3", "4"}, (d, w) -> {
                            store.prefs().edit().putInt("columns", w + 2).apply();
                            renderSettings();
                        }).show()));
        root.addView(c);
        LinearLayout trCard = card(CARD_BG);
        trCard.addView(libraryRow("⇅", L("Transfers","Transfers"),
                L("Upload/download speed, queue, pause/resume",
                  "Upload/download speed, queue, pause/resume"),
                v -> showTransfers()));
        root.addView(trCard);
        root.addView(autoBackupCard());
        root.addView(appLockCard());
        root.addView(storageAnalysisCard());
        startSettingsPoller();
        LinearLayout about = card(CARD_BG);
        about.addView(tv("🪺 Nestnix 1.8.0", 17, INK, true));
        about.addView(tv("তোমার নিজের Telegram cloud — প্রতিটা folder তোমার private channel।"
                + " Vault PIN শুধু app-এর ভেতরটা lock করে।", 13, MUTED, false));
        root.addView(about);
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
        root.addView(pillBtn("Logout / লগআউট", CHIP_BG, MUTED, v -> resetSetup()));
    }

    // ---------- Auto Backup (Settings card) ----------
    private LinearLayout autoBackupCard() {
        LinearLayout c = card(CARD_BG);
        c.addView(tv("☁️ Auto Backup", 19, INK, true));
        TextView sub = tv("নতুন ছবি/ভিডিও নিজে নিজে তোমার private backup folder-এ"
                + " original quality-তে উঠে যাবে। ফোনের file মুছবে না।",
                13, MUTED, false);
        sub.setLayoutParams(lp(-1, -2, 4, 6));
        c.addView(sub);
        c.addView(backupToggleRow("📷 Camera photos & videos",
                "DCIM/Camera", AutoBackup.SRC_CAMERA));
        c.addView(divider());
        c.addView(backupToggleRow("📸 Screenshots photos & videos",
                "Pictures/Screenshots", AutoBackup.SRC_SCREENSHOTS));
        c.addView(divider());
        c.addView(backupToggleRow("💬 WhatsApp photos & videos",
                "WhatsApp Images & Video", AutoBackup.SRC_WHATSAPP));
        c.addView(divider());
        // Wi-Fi only (default ON)
        LinearLayout wifiRow = new LinearLayout(this);
        wifiRow.setOrientation(LinearLayout.HORIZONTAL);
        wifiRow.setGravity(Gravity.CENTER_VERTICAL);
        wifiRow.setPadding(0, dp(8), 0, dp(8));
        LinearLayout wifiText = new LinearLayout(this);
        wifiText.setOrientation(LinearLayout.VERTICAL);
        wifiText.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        wifiText.addView(tv("📶 Wi-Fi only", 16, INK, true));
        wifiText.addView(tv("Mobile data-তে backup চলবে না", 12, MUTED, false));
        wifiRow.addView(wifiText);
        Switch wifiSwitch = new Switch(this);
        wifiSwitch.setChecked(AutoBackup.wifiOnly(this));
        wifiSwitch.setOnCheckedChangeListener((v, on) -> {
            AutoBackup.setWifiOnly(this, on);
            AutoBackup.schedulePeriodic(this);
            if (!on) AutoBackup.scheduleOneOff(this);
            toast(on ? "📶 Wi-Fi only চালু" : "📶 Wi-Fi only বন্ধ");
        });
        wifiRow.addView(wifiSwitch);
        c.addView(wifiRow);
        c.addView(divider());
        // Chosen SAF folders
        for (String treeUri : AutoBackup.safFolders(this)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView name = tv("📁 " + AutoBackup.safDisplayName(this, treeUri),
                    15, INK, true);
            name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(name);
            TextView remove = tv("✕ Remove", 13, Color.parseColor("#D92D20"), true);
            remove.setPadding(dp(10), dp(6), dp(4), dp(6));
            remove.setOnClickListener(v -> {
                try {
                    getContentResolver().releasePersistableUriPermission(
                            Uri.parse(treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                AutoBackup.removeSafFolder(this, treeUri);
                AutoBackup.schedulePeriodic(this);
                toast("Folder সরানো হয়েছে");
                renderSettings();
            });
            row.addView(remove);
            c.addView(row);
            c.addView(divider());
        }
        c.addView(pillBtn("+ Choose any folder", CHIP_BG, INK, v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK_TREE);
        }));
        settingsRunningShown = AutoBackup.isRunning();
        autoBackupStatus = tv(AutoBackup.statusSummary(this), 13, MUTED, false);
        autoBackupStatus.setLayoutParams(lp(-1, -2, 6, 6));
        c.addView(autoBackupStatus);
        if (AutoBackup.isRunning()) {
            c.addView(pillBtn("⏸ Pause / Cancel current backup",
                    Color.parseColor("#D92D20"), Color.WHITE, v -> {
                        AutoBackup.requestCancel();
                        toast("Backup pause হচ্ছে — বাকি file পরে আবার চলবে");
                    }));
        } else {
            c.addView(pillBtn("☁️ Backup now", BLUE, Color.WHITE, v -> backupNow()));
        }
        return c;
    }
    private LinearLayout backupToggleRow(String title, String sub, String source) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        text.addView(tv(title, 16, INK, true));
        text.addView(tv(sub, 12, MUTED, false));
        row.addView(text);
        Switch sw = new Switch(this);
        sw.setChecked(AutoBackup.enabled(this, source));
        sw.setOnCheckedChangeListener((v, on) -> {
            if (suppressToggleEvent) return;
            if (!on) {
                AutoBackup.setEnabled(this, source, false);
                AutoBackup.schedulePeriodic(this);
                toast("Auto Backup বন্ধ: " + title);
                return;
            }
            if (AutoBackup.hasMediaPermission(this)) {
                enableBackupSource(source, title);
            } else {
                // Turn back off until permission is granted (result handler
                // re-enables + re-renders on grant).
                pendingBackupSource = source;
                suppressToggleEvent = true;
                sw.setChecked(false);
                suppressToggleEvent = false;
                requestPermissions(AutoBackup.mediaPermissions(), REQ_MEDIA);
            }
        });
        row.addView(sw);
        return row;
    }
    private void enableBackupSource(String source, String title) {
        AutoBackup.setEnabled(this, source, true);
        requestNotificationPermission();
        AutoBackup.schedulePeriodic(this);
        AutoBackup.scheduleOneOff(this);
        toast("☁️ Auto Backup চালু: " + title);
        renderSettings();
    }
    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATION);
        }
    }
    private void backupNow() {
        if (!AutoBackup.anyEnabled(this)) {
            toast("আগে উপরে একটা source চালু করো বা folder choose করো");
            return;
        }
        if (AutoBackup.mediaSourceEnabled(this)
                && !AutoBackup.hasMediaPermission(this)) {
            pendingBackupSource = null;
            requestPermissions(AutoBackup.mediaPermissions(), REQ_MEDIA);
            toast("ছবি/ভিডিও পড়ার permission লাগবে");
            return;
        }
        if (AutoBackup.wifiOnly(this) && !AutoBackup.onWifi(this)) {
            AutoBackup.scheduleOneOff(this);
            toast("📶 Wi-Fi only চালু — Wi-Fi এলে backup নিজে চলবে");
            renderSettings();
            return;
        }
        requestNotificationPermission();
        AutoBackup.startService(this);
        toast("☁️ Backup শুরু হয়েছে");
        renderSettings(); // shows Pause/Cancel + live status
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms,
                                                     int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        boolean allGranted = results.length > 0;
        for (int r : results)
            if (r != PackageManager.PERMISSION_GRANTED) allGranted = false;
        if (req == REQ_MEDIA) {
            if (allGranted) {
                if (pendingBackupSource != null) {
                    String source = pendingBackupSource;
                    pendingBackupSource = null;
                    enableBackupSource(source, source);
                } else {
                    toast("Permission পেয়েছি ✅ — আবার Backup now চাপো");
                    if ("settings".equals(screen)) renderSettings();
                }
            } else {
                pendingBackupSource = null;
                toast("Permission ছাড়া ছবি/ভিডিও backup হবে না — toggle বন্ধ থাকল।"
                        + " চাইলে পরে আবার চালু করে Allow দাও।");
                if ("settings".equals(screen)) renderSettings();
            }
        } else if (req == REQ_NOTIFICATION && !allGranted) {
            // Backup still runs; only the progress notification is hidden.
            toast("Notification permission নেই — backup চলবে, কিন্তু progress"
                    + " notification দেখা যাবে না।");
        }
    }
    /** Refreshes the Auto Backup status line while Settings is open. */
    private void startSettingsPoller() {
        if (settingsPollerRunning) return;
        settingsPollerRunning = true;
        root.postDelayed(new Runnable() {
            @Override public void run() {
                if (!"settings".equals(screen)) {
                    settingsPollerRunning = false;
                    return;
                }
                if (AutoBackup.isRunning() != settingsRunningShown) {
                    settingsPollerRunning = false;
                    renderSettings(); // Backup now <-> Pause button swap
                    return;
                }
                if (autoBackupStatus != null)
                    autoBackupStatus.setText(AutoBackup.statusSummary(MainActivity.this));
                root.postDelayed(this, 3000);
            }
        }, 3000);
    }

    // ---------- Folder loading / stats ----------
    private void createFolder(String name) {
        if (name.isEmpty()) { toast("Folder-এর নাম দাও"); return; }
        setStatus("Folder তৈরি হচ্ছে…");
        send(new TdApi.CreateNewSupergroupChat(name, false, true,
                MARKER + " — private cloud storage (Nestnix)", null, 0, false), r -> {
            if (r instanceof TdApi.Chat) {
                TdApi.Chat c = (TdApi.Chat) r;
                Set<String> saved = new HashSet<>(
                        store.prefs().getStringSet("folder_ids", new HashSet<>()));
                saved.add(String.valueOf(c.id));
                store.prefs().edit().putStringSet("folder_ids", saved).apply();
                toast("Folder তৈরি হয়েছে ✅");
                screen = "home";
                loadFolders();
            } else if (r instanceof TdApi.Error) {
                setStatus("Error: " + ((TdApi.Error) r).message);
            }
        });
    }
    private void loadFolders() {
        setStatus("Folder লোড হচ্ছে…");
        send(new TdApi.GetChats(new TdApi.ChatListMain(), 200), r -> {
            if (!(r instanceof TdApi.Chats)) {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
                return;
            }
            long[] ids = ((TdApi.Chats) r).chatIds;
            Set<String> saved = store.prefs().getStringSet("folder_ids", new HashSet<>());
            List<Folder> found = new ArrayList<>();
            if (ids.length == 0) { onFoldersLoaded(found); return; }
            java.util.List<Long> allIds = new ArrayList<>();
            for (long id : ids) allIds.add(id);
            for (String ls : store.prefs().getStringSet("linked_ids", new HashSet<>())) {
                try {
                    long lid = Long.parseLong(ls);
                    if (!allIds.contains(lid)) allIds.add(lid);
                } catch (Exception ignored) {}
            }
            final int[] pending = {allIds.size()};
            if (allIds.isEmpty()) { onFoldersLoaded(found); return; }
            for (long id : allIds) {
                send(new TdApi.GetChat(id), cr -> {
                    if (cr instanceof TdApi.Chat) {
                        TdApi.Chat c = (TdApi.Chat) cr;
                        // Saved Messages as a folder
                        if (c.type instanceof TdApi.ChatTypePrivate
                                && myId != 0
                                && ((TdApi.ChatTypePrivate) c.type).userId == myId) {
                            Folder f = new Folder(); f.chatId = c.id;
                            f.title = "🔖 Saved Messages";
                            store.prefs().edit().putLong("saved_chat_id", c.id).apply();
                            found.add(f);
                            if (--pending[0] == 0) onFoldersLoaded(found);
                            return;
                        }
                        if (c.type instanceof TdApi.ChatTypeSupergroup
                                && ((TdApi.ChatTypeSupergroup) c.type).isChannel) {
                            Set<String> linked = store.prefs().getStringSet(
                                    "linked_ids", new HashSet<>());
                            if (linked.contains(String.valueOf(c.id))) {
                                Folder f = new Folder(); f.chatId = c.id;
                                f.title = "🔗 " + c.title;
                                found.add(f);
                                if (--pending[0] == 0) onFoldersLoaded(found);
                                return;
                            }
                            if (saved.contains(String.valueOf(c.id))) {
                                Folder f = new Folder(); f.chatId = c.id; f.title = c.title;
                                found.add(f);
                                if (--pending[0] == 0) onFoldersLoaded(found);
                                return;
                            }
                            long sgId = ((TdApi.ChatTypeSupergroup) c.type).supergroupId;
                            // Nestnix folders (marker) + every channel the
                            // user owns or administers (linked folders).
                            send(new TdApi.GetSupergroup(sgId), sr -> {
                                boolean mine = sr instanceof TdApi.Supergroup
                                        && (((TdApi.Supergroup) sr).status
                                                instanceof TdApi.ChatMemberStatusCreator
                                            || ((TdApi.Supergroup) sr).status
                                                instanceof TdApi.ChatMemberStatusAdministrator);
                                if (mine) {
                                    Folder f = new Folder(); f.chatId = c.id;
                                    f.title = "🔗 " + c.title;
                                    found.add(f);
                                    if (--pending[0] == 0) onFoldersLoaded(found);
                                    return;
                                }
                                send(new TdApi.GetSupergroupFullInfo(sgId), fr -> {
                                    if (fr instanceof TdApi.SupergroupFullInfo
                                            && ((TdApi.SupergroupFullInfo) fr).description != null
                                            && ((TdApi.SupergroupFullInfo) fr).description.contains(MARKER)) {
                                        Folder f = new Folder(); f.chatId = c.id; f.title = c.title;
                                        found.add(f);
                                    }
                                    if (--pending[0] == 0) onFoldersLoaded(found);
                                });
                            });
                            return;
                        }
                    }
                    if (--pending[0] == 0) onFoldersLoaded(found);
                });
            }
        });
    }
    private void onFoldersLoaded(List<Folder> found) {
        folders.clear(); folders.addAll(found);
        statsLoaded = false;
        renderHome();
        loadStats();
    }
    /** Real counts/sizes from each folder's latest 100 files. */
    private void loadStats() {
        allItems.clear();
        if (folders.isEmpty()) { statsLoaded = true; renderHome(); return; }
        final int[] pending = {folders.size()};
        for (Folder f : folders) {
            send(new TdApi.GetChatHistory(f.chatId, 0, 0, 100, false), r -> {
                f.count = 0; f.size = 0;
                if (r instanceof TdApi.Messages) {
                    for (TdApi.Message m : ((TdApi.Messages) r).messages) {
                        Item it = parseItem(m, f);
                        if (it != null) {
                            // Vault files stay out of Library/search/stats.
                            if (!isVault(f)) allItems.add(it);
                            f.count++; f.size += it.size;
                        }
                    }
                }
                if (--pending[0] == 0) {
                    statsLoaded = true;
                    setStatus("");
                    renderHome();
                }
            });
        }
    }

    // ---------- Folder / library file lists ----------
    private void openFolder(Folder f) {
        screen = "folder";
        showNav(true);
        currentFolder = f;
        root.removeAllViews();
        root.addView(badge("📁  Folder"));
        root.addView(heading(f.title + "\n", "এর file গুলো", ORANGE));
        root.addView(statusView());
        EditText search = input("🔍  Search files…", InputType.TYPE_CLASS_TEXT);
        root.addView(search);
        File cover = coverFile(f.chatId);
        if (cover.exists()) {
            ImageView banner = new ImageView(this);
            banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Bitmap cb = BitmapFactory.decodeFile(cover.getAbsolutePath());
            if (cb != null) banner.setImageBitmap(cb);
            banner.setLayoutParams(lp(-1, dp(150), 6, 6));
            root.addView(banner);
        }
        root.addView(pillBtn("⬆  Upload File", DARK, Color.WHITE, v -> pickFile()));
        root.addView(pillBtn(L("⬇  আরও পুরনো file লোড করো","⬇  Load older files"),
                CARD_BG, BLUE, v -> loadOlderFiles()));
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { renderItems(s.toString()); }
            public void afterTextChanged(android.text.Editable s) {}
        });
        loadFiles();
    }
    private void loadFiles() {
        if (currentFolder == null) return;
        setStatus("File লোড হচ্ছে…");
        send(new TdApi.GetChatHistory(currentFolder.chatId, 0, 0, 100, false), r -> {
            items.clear();
            oldestMessageId = 0;
            if (r instanceof TdApi.Messages) {
                for (TdApi.Message m : ((TdApi.Messages) r).messages) {
                    oldestMessageId = m.id;
                    Item it = parseItem(m, currentFolder);
                    if (it != null) items.add(it);
                }
                long total = 0; for (Item it : items) total += it.size;
                setStatus(items.size() + " files • মোট " + humanSize(total)
                        + " • tap = preview/play, long-press = offline/star");
            } else if (r instanceof TdApi.Error) {
                setStatus("Error: " + ((TdApi.Error) r).message);
            }
            renderItems("");
        });
    }
    private void showLibrary(String filter, String title, String query) {
        screen = "library";
        showNav(true);
        items.clear();
        Set<String> starred = store.prefs().getStringSet("starred", new HashSet<>());
        for (Item i : allItems) {
            boolean ok;
            switch (filter) {
                case "media": ok = "photo".equals(i.kind) || "video".equals(i.kind); break;
                case "starred": ok = starred.contains(String.valueOf(i.messageId)); break;
                case "search": ok = i.name.toLowerCase(Locale.ROOT)
                        .contains(query.toLowerCase(Locale.ROOT)); break;
                default: ok = filter.equals(i.kind);
            }
            if (ok) items.add(i);
        }
        root.removeAllViews();
        root.addView(badge("📚  Library"));
        root.addView(heading(title + "\n", items.size() + " files", BLUE));
        root.addView(statusView());
        if (!statsLoaded) setStatus("এখনো সব folder লোড হয়নি — Home-এ গিয়ে Refresh করো।");
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
        renderItems("");
    }
    private Item parseItem(TdApi.Message m, Folder f) {
        Item it = new Item();
        it.messageId = m.id; it.date = m.date;
        it.chatId = f.chatId; it.folderTitle = f.title;
        TdApi.MessageContent c = m.content;
        if (c instanceof TdApi.MessageDocument) {
            TdApi.Document d = ((TdApi.MessageDocument) c).document;
            it.fileId = d.document.id; it.size = d.document.size;
            it.name = d.fileName; it.mime = d.mimeType;
            // Auto Backup uploads media as documents — classify by mime so
            // they preview/stream like native photos/videos/audio.
            if (it.mime != null && it.mime.startsWith("image/")) { it.kind = "photo"; it.emoji = "🖼️"; }
            else if (it.mime != null && it.mime.startsWith("video/")) { it.kind = "video"; it.emoji = "🎬"; }
            else if (it.mime != null && it.mime.startsWith("audio/")) { it.kind = "audio"; it.emoji = "🎵"; }
            else { it.kind = "doc"; it.emoji = "📄"; }
            if (d.thumbnail != null && d.thumbnail.file != null) {
                it.thumbFileId = d.thumbnail.file.id;
                it.previewFileId = d.thumbnail.file.id;
            }
            if (d.minithumbnail != null) it.miniThumb = d.minithumbnail.data;
        } else if (c instanceof TdApi.MessagePhoto) {
            TdApi.Photo photo = ((TdApi.MessagePhoto) c).photo;
            TdApi.PhotoSize[] sizes = photo.sizes;
            if (sizes.length == 0) return null;
            TdApi.PhotoSize best = sizes[sizes.length - 1];
            it.fileId = best.photo.id; it.size = best.photo.size;
            it.name = "photo_" + m.id + ".jpg"; it.kind = "photo"; it.emoji = "🖼️";
            it.mime = "image/jpeg";
            for (TdApi.PhotoSize ps : sizes) {
                // Sharp grid cover: smallest size that is at least
                // 800px wide (never upscale a tiny thumb when a
                // larger one exists); fall back to largest below.
                if (it.thumbFileId == 0 && ps.width >= 800)
                    it.thumbFileId = ps.photo.id;
                if (ps.width <= 1280) it.previewFileId = ps.photo.id;
            }
            if (it.thumbFileId == 0) it.thumbFileId = best.photo.id;
            if (it.previewFileId == 0) it.previewFileId = best.photo.id;
            if (photo.minithumbnail != null) it.miniThumb = photo.minithumbnail.data;
        } else if (c instanceof TdApi.MessageVideo) {
            TdApi.Video v = ((TdApi.MessageVideo) c).video;
            it.fileId = v.video.id; it.size = v.video.size;
            it.name = (v.fileName == null || v.fileName.isEmpty())
                    ? "video_" + m.id + ".mp4" : v.fileName;
            it.kind = "video"; it.emoji = "🎬"; it.mime = v.mimeType;
            it.duration = v.duration;
            if (v.thumbnail != null && v.thumbnail.file != null) {
                it.thumbFileId = v.thumbnail.file.id;
                it.previewFileId = v.thumbnail.file.id;
            }
            if (v.minithumbnail != null) it.miniThumb = v.minithumbnail.data;
        } else if (c instanceof TdApi.MessageAudio) {
            TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
            it.fileId = a.audio.id; it.size = a.audio.size;
            it.name = a.fileName; it.kind = "audio"; it.emoji = "🎵";
            it.mime = a.mimeType; it.duration = a.duration;
            if (a.albumCoverThumbnail != null && a.albumCoverThumbnail.file != null) {
                it.thumbFileId = a.albumCoverThumbnail.file.id;
                it.previewFileId = a.albumCoverThumbnail.file.id;
            }
            if (a.albumCoverMinithumbnail != null)
                it.miniThumb = a.albumCoverMinithumbnail.data;
        } else return null;
        if (it.name == null || it.name.isEmpty()) it.name = "file_" + m.id;
        // .ts/.mkv/.avi etc. open in the player (codec permitting)
        String lower = it.name.toLowerCase(Locale.ROOT);
        if ("doc".equals(it.kind)) {
            if (lower.matches(".*\\.(ts|mkv|avi|mov|webm|m4v|3gp|flv|wmv|mpg|mpeg)$")) {
                it.kind = "video"; it.emoji = "🎬";
                if (it.mime == null) it.mime = "video/*";
            } else if (lower.matches(".*\\.(mp3|m4a|ogg|opus|flac|wav|aac)$")) {
                it.kind = "audio"; it.emoji = "🎵";
            } else if (lower.matches(".*\\.(jpg|jpeg|png|gif|webp|bmp|heic)$")) {
                it.kind = "photo"; it.emoji = "🖼️";
            }
        }
        String renamed = store.prefs().getString(
                "rename_" + it.chatId + "_" + it.messageId, null);
        if (renamed != null && !renamed.isEmpty()) it.name = renamed;
        return it;
    }
    private void renderItems(String query) {
        runOnUiThread(() -> {
            for (int i = root.getChildCount() - 1; i >= 0; i--)
                if ("item".equals(root.getChildAt(i).getTag())) root.removeViewAt(i);
            sortItems(items);
            String q = query.toLowerCase(Locale.ROOT);
            SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy", Locale.getDefault());
            Set<String> starred = store.prefs().getStringSet("starred", new HashSet<>());
            int shown = 0;
            LinearLayout gridRow = null;
            Set<String> binned = store.prefs().getStringSet("recycle", new HashSet<>());
            long nowSec = System.currentTimeMillis() / 1000;
            for (Item it : items) {
                if (!"recycle".equals(screen)
                        && binned.contains(it.chatId + ":" + it.messageId)) continue;
                if ("today".equals(dateFilter) && nowSec - it.date > 86400) continue;
                if ("week".equals(dateFilter) && nowSec - it.date > 7 * 86400) continue;
                if ("month".equals(dateFilter) && nowSec - it.date > 30L * 86400) continue;
                if ("year".equals(dateFilter) && nowSec - it.date > 365L * 86400) continue;
                String tags = store.prefs().getString(
                        "tags_" + it.chatId + "_" + it.messageId, "");
                if (!q.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(q)
                        && !tags.toLowerCase(Locale.ROOT).contains(q)) continue;
                shown++;
                if (gridView()) {
                    // Gallery card IS the cover: fixed 4:5 aspect,
                    // thumbnail fills it entirely, name/meta overlay
                    // at the bottom. No tall empty white card.
                    View gcard = gridCard(it, fmt, starred);
                    int cols = Math.max(2, Math.min(4,
                            store.prefs().getInt("columns", 2)));
                    int col = (shown - 1) % cols;
                    LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(0, -2, 1);
                    gp.setMargins(col == 0 ? 0 : dp(6), dp(6),
                            col == cols - 1 ? 0 : dp(6), dp(6));
                    gcard.setLayoutParams(gp);
                    if (col == 0) {
                        gridRow = new LinearLayout(this);
                        gridRow.setOrientation(LinearLayout.HORIZONTAL);
                        gridRow.setTag("item");
                        root.addView(gridRow);
                    }
                    if (gridRow != null) gridRow.addView(gcard);
                    continue;
                }
                LinearLayout row = card(CARD_BG);
                row.setTag("item");
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.addView(thumbView(it, false));
                LinearLayout t = new LinearLayout(this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setPadding(dp(14), 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                String selKey = it.chatId + ":" + it.messageId;
                TextView name = tv((selected.contains(selKey) ? "☑ " : "")
                        + (starred.contains(String.valueOf(it.messageId)) ? "⭐ " : "")
                        + it.name, 15, INK, true);
                name.setMaxLines(2);
                t.addView(name);
                boolean isOffline = OfflineStore.get(this,
                        OfflineStore.key(it.chatId, it.messageId)) != null;
                t.addView(tv(humanSize(it.size) + " • "
                        + fmt.format(new Date(it.date * 1000L))
                        + (it.duration > 0 ? " • ▶ " + (it.duration / 60) + ":"
                                + String.format(Locale.US, "%02d", it.duration % 60) : "")
                        + (isOffline ? " • ⬇ Offline" : "")
                        + ("library".equals(screen) ? " • 📁 " + it.folderTitle : ""),
                        12, isOffline ? GREEN : MUTED, false));
                row.addView(t);
                row.addView(tv("video".equals(it.kind) || "audio".equals(it.kind)
                        ? "▶" : "›", 20, BLUE, true));
                row.setOnClickListener(v -> openItem(it, items));
                row.setOnLongClickListener(v -> { itemMenu(it); return true; });
                root.addView(row);
            }
            int cols2 = Math.max(2, Math.min(4, store.prefs().getInt("columns", 2)));
            if (gridView() && shown % cols2 != 0 && gridRow != null) {
                for (int i = shown % cols2; i < cols2; i++) {
                    View sp = new View(this);
                    sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1));
                    gridRow.addView(sp);
                }
            }
            if (false) {
                View spacer = new View(this);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1));
                gridRow.addView(spacer);
            }
            if (shown == 0) {
                LinearLayout empty = card(CARD_BG);
                empty.setTag("item");
                empty.addView(tv("কোনো file নেই।", 15, INK, true));
                empty.addView(tv("Upload করে প্রথম file-টা রাখো।", 13, MUTED, false));
                root.addView(empty);
            }
        });
    }
    private void toggleStar(Item it) {
        Set<String> s = new HashSet<>(store.prefs().getStringSet("starred", new HashSet<>()));
        String key = String.valueOf(it.messageId);
        if (s.contains(key)) { s.remove(key); toast("Star সরানো হয়েছে"); }
        else { s.add(key); toast("⭐ Starred-এ যোগ হয়েছে"); }
        store.prefs().edit().putStringSet("starred", s).apply();
        renderItems("");
    }
    private String humanSize(long s) {
        if (s < 1024) return s + " B";
        if (s < 1024 * 1024) return String.format(Locale.US, "%.1f KB", s / 1024.0);
        if (s < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", s / 1048576.0);
        return String.format(Locale.US, "%.2f GB", s / 1073741824.0);
    }

    // ---------- Upload / download ----------
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_TREE) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException e) {
                toast("Folder permission রাখা গেল না — আবার choose করো");
                return;
            }
            AutoBackup.addSafFolder(this, tree.toString());
            requestNotificationPermission();
            AutoBackup.schedulePeriodic(this);
            AutoBackup.scheduleOneOff(this);
            toast("📁 Folder যোগ হয়েছে: "
                    + AutoBackup.safDisplayName(this, tree.toString()));
            renderSettings();
            return;
        }
        if (req == PICK_COVER) {
            if (res == RESULT_OK && data != null && data.getData() != null
                    && pendingCoverChat != 0) saveCover(pendingCoverChat, data.getData());
            pendingCoverChat = 0;
            return;
        }
        if (req == EDIT_PHOTO) {
            if (res == RESULT_OK && data != null && currentFolder != null) {
                String path = data.getStringExtra("path");
                if (path != null) uploadLocalFile(currentFolder, new File(path));
            }
            return;
        }
        if (req != PICK_FILE || res != RESULT_OK || data == null || data.getData() == null) return;
        if (currentFolder == null) return;
        uploadUri(currentFolder, data.getData());
    }
    private void uploadUri(Folder folder, Uri uri) {
        setStatus("Upload প্রস্তুত হচ্ছে…");
        new Thread(() -> {
            try {
                String name = queryName(uri);
                for (Item ex : allItems) {
                    if (ex.chatId == folder.chatId
                            && ex.name.equalsIgnoreCase(name)) {
                        setStatus("⏭ Skip: একই নামের file folder-এ আগেই আছে — " + name);
                        toast("⏭ একই নাম আছে, upload skip হলো");
                        return;
                    }
                }
                TransferService.start(this, "⬆ Upload: " + name);
                File tmp = new File(getCacheDir(), "up_" + System.currentTimeMillis() + "_" + name);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                uploadTracked(folder, tmp, name, ok -> {
                    if (ok && "home".equals(screen)) loadFolders();
                });
            } catch (Exception e) {
                setStatus("Upload failed: " + e.getMessage());
            }
        }).start();
    }
    private String queryName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) return c.getString(i);
            }
        } catch (Exception ignored) {}
        return "file_" + System.currentTimeMillis();
    }
    // ---------- Preview / streaming / offline ----------
    /** Tap: online preview (photo/doc) or streaming (video/audio) inside
     *  the app; uses the offline copy when one exists. */
    private void openItem(Item it, List<Item> context) {
        List<MediaActivity.Entry> playlist = new ArrayList<>();
        int start = 0;
        if ("photo".equals(it.kind) || "video".equals(it.kind)
                || "audio".equals(it.kind)) {
            for (Item p : context) {
                if (!it.kind.equals(p.kind)) continue;
                if (p.messageId == it.messageId && p.chatId == it.chatId)
                    start = playlist.size();
                playlist.add(entryOf(p));
            }
        } else {
            playlist.add(entryOf(it));
        }
        MediaActivity.playlist = playlist;
        MediaActivity.startIndex = start;
        Intent i = new Intent(this, MediaActivity.class);
        i.putExtra("fileId", it.fileId);
        i.putExtra("name", it.name);
        i.putExtra("kind", it.kind);
        i.putExtra("size", it.size);
        startActivity(i);
    }
    private MediaActivity.Entry entryOf(Item it) {
        OfflineStore.Entry off = OfflineStore.get(this,
                OfflineStore.key(it.chatId, it.messageId));
        String local = off == null ? null
                : OfflineStore.fileOf(this, off).getAbsolutePath();
        MediaActivity.Entry e = new MediaActivity.Entry(it.fileId, it.name,
                it.kind, it.size, local, it.miniThumb);
        e.previewFileId = it.previewFileId;
        return e;
    }
    private void itemMenu(Item it) {
        String key = OfflineStore.key(it.chatId, it.messageId);
        boolean isOffline = OfflineStore.get(this, key) != null;
        boolean starred = store.prefs().getStringSet("starred", new HashSet<>())
                .contains(String.valueOf(it.messageId));
        boolean binned = store.prefs().getStringSet("recycle", new HashSet<>())
                .contains(it.chatId + ":" + it.messageId);
        String selKey = it.chatId + ":" + it.messageId;
        java.util.List<String> opts = new ArrayList<>();
        opts.add(("video".equals(it.kind) || "audio".equals(it.kind))
                ? "▶  Play (streaming)" : "👁  Preview");
        opts.add(selected.contains(selKey) ? "☑  Deselect" : "☐  Select (multi-select)");
        opts.add(isOffline ? "🗑  Remove offline copy"
                : "⬇  Make offline (শুধু app-এর ভেতরে)");
        opts.add("💾  Save to phone (Downloads)");
        opts.add(starred ? "⭐  Favourite সরাও" : "⭐  Favourite দাও");
        opts.add("🏷  Tags");
        opts.add("✏️  Rename (Telegram-এ আসল নাম)");
        opts.add("📋  Copy to folder…");
        opts.add("📤  Share file");
        opts.add("🔗  Copy message link");
        opts.add("📁  Move to folder…");
        opts.add("🔒  Move to Vault");
        if ("photo".equals(it.kind)) opts.add("🎨  Photo editor");
        if (it.name.toLowerCase(Locale.ROOT).endsWith(".zip"))
            opts.add("🗜  Extract ZIP to folder");
        opts.add(binned ? "♻️  Restore from Recycle bin" : "🗑  Delete (Recycle bin)");
        if (binned) opts.add("⛔  Delete permanently");
        String[] options = opts.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle(it.name)
                .setItems(options, (d, w) -> {
                    String o = options[w];
                    if (o.contains("Play") || o.contains("Preview")) openItem(it, items);
                    else if (o.contains("Select") || o.contains("Deselect")) {
                        if (selected.contains(selKey)) selected.remove(selKey);
                        else selected.add(selKey);
                        toast(selected.size() + " selected — Folder tab-এ action bar পাবে");
                        renderItems("");
                    }
                    else if (o.contains("offline copy") || o.contains("Make offline")) {
                        if (isOffline) {
                            OfflineStore.remove(this, key);
                            toast("Offline copy মুছে গেছে");
                            renderItems("");
                        } else makeOffline(it);
                    }
                    else if (o.contains("Save to phone")) exportToDownloads(it);
                    else if (o.contains("Favourite")) toggleStar(it);
                    else if (o.contains("Tags")) editTags(it);
                    else if (o.contains("Rename")) renameItem(it);
                    else if (o.contains("Share file")) shareFile(it);
                    else if (o.contains("Copy message link")) copyMessageLink(it);
                    else if (o.contains("Copy to folder")) copyItem(it, null);
                    else if (o.contains("Move to folder")) moveItem(it, null);
                    else if (o.contains("Move to Vault")) moveToVault(it);
                    else if (o.contains("Photo editor")) editPhoto(it);
                    else if (o.contains("Extract ZIP")) extractZip(it);
                    else if (o.contains("Restore")) setBinned(it, false);
                    else if (o.contains("permanently")) deleteForever(it);
                    else if (o.contains("Delete")) setBinned(it, true);
                }).show();
    }
    /** Download into app-private storage only — never gallery/Downloads. */
    private void makeOffline(Item it) {
        if (offlineDownloading.containsKey(it.fileId)) {
            toast("Offline download চলছেই…");
            return;
        }
        offlineDownloading.put(it.fileId, it);
        Transfers.Entry te = Transfers.add(it.name, "offline", it.size);
        te.fileId = it.fileId;
        te.onPause = () -> {
            send(new TdApi.CancelDownloadFile(it.fileId, false), r -> {});
            te.state = Transfers.PAUSED;
        };
        te.onResume = () -> {
            te.state = Transfers.ACTIVE;
            send(new TdApi.DownloadFile(it.fileId, 24, 0, 0, false), r -> {});
        };
        te.onCancel = () -> {
            send(new TdApi.CancelDownloadFile(it.fileId, false), r -> {});
            offlineDownloading.remove(it.fileId);
            Transfers.finish(te, Transfers.CANCELLED);
        };
        setStatus("⬇ Offline হচ্ছে: " + it.name);
        send(new TdApi.DownloadFile(it.fileId, 24, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    finishOffline(it, f.local.path);
            } else if (r instanceof TdApi.Error) {
                offlineDownloading.remove(it.fileId);
                Transfers.finish(Transfers.byFileId(it.fileId), Transfers.FAILED);
                setStatus("Offline error: " + ((TdApi.Error) r).message);
            }
        });
    }
    private void finishOffline(Item it, String tdPath) {
        offlineDownloading.remove(it.fileId);
        Transfers.finish(Transfers.byFileId(it.fileId), Transfers.DONE);
        new Thread(() -> {
            try {
                String key = OfflineStore.key(it.chatId, it.messageId);
                String localName = OfflineStore.localNameFor(key, it.name);
                File dest = new File(OfflineStore.dir(this), localName);
                try (InputStream in = new FileInputStream(tdPath);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                OfflineStore.Entry e = new OfflineStore.Entry();
                e.key = key; e.name = it.name; e.kind = it.kind;
                e.size = dest.length(); e.date = it.date;
                e.folderTitle = it.folderTitle; e.localName = localName;
                OfflineStore.put(this, e);
                setStatus("✅ Offline হয়ে গেছে: " + it.name
                        + " (শুধু app-এর ভেতরে)");
                toast("⬇ Offline ready — gallery-তে যাবে না");
                runOnUiThread(() -> renderItems(""));
            } catch (Exception e) {
                setStatus("Offline save failed: " + e.getMessage());
            }
        }).start();
    }
    private void showOffline() {
        screen = "offline";
        showNav(true);
        root.removeAllViews();
        root.addView(badge("⬇  Offline"));
        List<OfflineStore.Entry> entries = OfflineStore.list(this);
        root.addView(heading("Offline files\n",
                entries.size() + " files • " + humanSize(OfflineStore.totalSize(this)), GREEN));
        root.addView(tv("এগুলো শুধু Nestnix-এর ভেতরেই থাকে — ফোনের gallery বা "
                + "অন্য app-এ দেখা যায় না। Internet ছাড়াই চলবে।", 13, MUTED, false));
        root.addView(statusView());
        if (entries.isEmpty()) {
            LinearLayout empty = card(CARD_BG);
            empty.addView(tv("এখনো offline file নেই।", 15, INK, true));
            empty.addView(tv("যেকোনো file-এ long-press করে “Make offline” দাও।",
                    13, MUTED, false));
            root.addView(empty);
        }
        for (OfflineStore.Entry e : entries) {
            LinearLayout row = card(CARD_BG);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout obox = new FrameLayout(this);
            obox.setLayoutParams(new LinearLayout.LayoutParams(dp(76), dp(76)));
            obox.setBackground(rounded(CHIP_BG, 16));
            obox.setClipToOutline(true);
            ImageView oiv = new ImageView(this);
            oiv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            oiv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            obox.addView(oiv);
            String emoji = "photo".equals(e.kind) ? "🖼️" : "video".equals(e.kind)
                    ? "🎬" : "audio".equals(e.kind) ? "🎵" : "📄";
            TextView chip = tv(emoji, 24, MUTED, false);
            chip.setGravity(Gravity.CENTER);
            chip.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            obox.addView(chip);
            if ("photo".equals(e.kind) || "video".equals(e.kind)) {
                File of = OfflineStore.fileOf(this, e);
                new Thread(() -> {
                    Bitmap bmp = null;
                    try {
                        if ("photo".equals(e.kind))
                            bmp = decodeSampledFile(of.getAbsolutePath(), 400);
                        else {
                            android.media.MediaMetadataRetriever mmr =
                                    new android.media.MediaMetadataRetriever();
                            mmr.setDataSource(of.getAbsolutePath());
                            bmp = mmr.getFrameAtTime(1000000,
                                    android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                            mmr.release();
                        }
                    } catch (Exception ignored) {}
                    if (bmp != null) {
                        Bitmap fb = bmp;
                        runOnUiThread(() -> {
                            oiv.setImageBitmap(fb);
                            chip.setVisibility(View.GONE);
                        });
                    }
                }).start();
            }
            row.addView(obox);
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setPadding(dp(14), 0, 0, 0);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            TextView name = tv(e.name, 15, INK, true);
            name.setMaxLines(2);
            t.addView(name);
            t.addView(tv(humanSize(e.size) + " • 📁 " + e.folderTitle, 12, MUTED, false));
            row.addView(t);
            TextView del = tv("🗑", 18, MUTED, false);
            del.setPadding(dp(10), dp(8), dp(4), dp(8));
            del.setOnClickListener(v -> {
                OfflineStore.remove(this, e.key);
                toast("Offline copy মুছে গেছে");
                showOffline();
            });
            row.addView(del);
            row.setOnClickListener(v -> {
                List<MediaActivity.Entry> playlist = new ArrayList<>();
                int start = 0;
                if ("photo".equals(e.kind)) {
                    for (OfflineStore.Entry p : entries) {
                        if (!"photo".equals(p.kind)) continue;
                        if (p.key.equals(e.key)) start = playlist.size();
                        playlist.add(new MediaActivity.Entry(0, p.name, p.kind, p.size,
                                OfflineStore.fileOf(this, p).getAbsolutePath(), null));
                    }
                } else {
                    playlist.add(new MediaActivity.Entry(0, e.name, e.kind, e.size,
                            OfflineStore.fileOf(this, e).getAbsolutePath(), null));
                }
                MediaActivity.playlist = playlist;
                MediaActivity.startIndex = start;
                startActivity(new Intent(this, MediaActivity.class));
            });
            root.addView(row);
        }
        if (!entries.isEmpty())
            root.addView(pillBtn("🗑  সব offline মুছো", CHIP_BG, MUTED, v ->
                    new AlertDialog.Builder(this).setTitle(T("সব offline মুছবে?"))
                            .setMessage(T("শুধু ফোনের offline copy মুছবে, cloud-এর file থাকবে।"))
                            .setPositiveButton(T("মুছো"), (d, w) -> {
                                OfflineStore.clearAll(this);
                                showOffline();
                            })
                            .setNegativeButton(T("Cancel"), null).show()));
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
    }
    /** Gallery grid card: the cover IS the card (4:5 aspect computed
     *  from screen width / columns), thumbnail center-crop fills it
     *  completely, filename + size/duration overlay on a bottom
     *  gradient. No empty white space below the preview. */
    private View gridCard(Item it, SimpleDateFormat fmt, Set<String> starred) {
        int cols = Math.max(2, Math.min(4, store.prefs().getInt("columns", 2)));
        float density = getResources().getDisplayMetrics().density;
        int screenDp = (int) (getResources().getDisplayMetrics().widthPixels / density);
        int cardWDp = (screenDp - 40 - (cols - 1) * 12) / cols;
        int cardHDp = cardWDp * 5 / 4;
        FrameLayout frame = new FrameLayout(this);
        frame.setTag("item");
        frame.setBackground(rounded(CARD_BG, 20));
        frame.setClipToOutline(true);
        frame.setElevation(dp(4));
        View thumb = thumbView(it, true, cardHDp);
        thumb.setLayoutParams(new FrameLayout.LayoutParams(-1, dp(cardHDp)));
        frame.addView(thumb);
        // Bottom gradient + name/meta overlay
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setPadding(dp(10), dp(22), dp(10), dp(9));
        GradientDrawable shade = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, Color.argb(190, 0, 0, 0)});
        overlay.setBackground(shade);
        String selKey = it.chatId + ":" + it.messageId;
        TextView name = tv((selected.contains(selKey) ? "☑ " : "")
                + (starred.contains(String.valueOf(it.messageId)) ? "⭐ " : "")
                + it.name, 13, Color.WHITE, true);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overlay.addView(name);
        boolean isOffline = OfflineStore.get(this,
                OfflineStore.key(it.chatId, it.messageId)) != null;
        TextView meta = tv(humanSize(it.size)
                + (it.duration > 0 ? " • ▶ " + (it.duration / 60) + ":"
                        + String.format(Locale.US, "%02d", it.duration % 60) : "")
                + (isOffline ? " • ⬇ Offline" : ""), 11, Color.WHITE, false);
        meta.setMaxLines(1);
        overlay.addView(meta);
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(-1, -2);
        op.gravity = Gravity.BOTTOM;
        overlay.setLayoutParams(op);
        frame.addView(overlay);
        frame.setOnClickListener(v -> openItem(it, items));
        frame.setOnLongClickListener(v -> { itemMenu(it); return true; });
        return frame;
    }
    /** Preview thumbnail. Grid: the cover fills the WHOLE card
     *  edge-to-edge (photo and video alike, center-crop, no letterbox,
     *  no small centered box); list: 88dp square. Uses the largest
     *  sensible TDLib thumbnail (<=800px photo size; the video/document
     *  thumbnail file) at high priority. The minithumbnail is shown
     *  stretched over the full card immediately as a blurred poster
     *  until the real thumbnail lands and replaces it, so a video
     *  cover is never a tiny image floating in an empty card.
     *  Gradient + icon only when there is no thumbnail at all.
     *  Decoded bitmaps are memory-cached; TDLib caches the files in
     *  its app-private dir (never the gallery). */
    private View thumbView(Item it, boolean big) {
        return thumbView(it, big, 0);
    }
    private View thumbView(Item it, boolean big, int heightDp) {
        int cols = Math.max(2, Math.min(4, store.prefs().getInt("columns", 2)));
        FrameLayout box = new FrameLayout(this);
        LinearLayout.LayoutParams bp = big
                ? new LinearLayout.LayoutParams(-1,
                        dp(heightDp > 0 ? heightDp
                                : cols <= 2 ? 210 : cols == 3 ? 150 : 118))
                : new LinearLayout.LayoutParams(dp(88), dp(88));
        box.setLayoutParams(bp);
        GradientDrawable grad = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{BLUE, Color.parseColor("#7C3AED")});
        grad.setCornerRadius(dp(big ? 20 : 16));
        box.setBackground(grad);
        box.setClipToOutline(true);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        box.addView(iv);
        // Placeholder (gradient + emoji) only until a poster lands.
        TextView ph = tv(it.emoji, big ? 44 : 26, Color.WHITE, false);
        ph.setGravity(Gravity.CENTER);
        ph.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        ph.setTag("ph");
        box.addView(ph);
        if ("video".equals(it.kind)) {
            TextView play = tv("▶", big ? 20 : 15, Color.WHITE, true);
            play.setGravity(Gravity.CENTER);
            play.setBackground(rounded(Color.argb(160, 0, 0, 0), 999));
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                    dp(big ? 48 : 34), dp(big ? 48 : 34));
            pp.gravity = Gravity.CENTER;
            play.setLayoutParams(pp);
            box.addView(play);
            if (it.duration > 0) {
                TextView dur = tv((it.duration / 60) + ":"
                        + String.format(Locale.US, "%02d", it.duration % 60),
                        11, Color.WHITE, true);
                dur.setBackground(rounded(Color.argb(150, 0, 0, 0), 8));
                dur.setPadding(dp(6), dp(2), dp(6), dp(2));
                FrameLayout.LayoutParams dp2 = new FrameLayout.LayoutParams(-2, -2);
                dp2.gravity = Gravity.BOTTOM | Gravity.END;
                dp2.setMargins(0, 0, dp(8), dp(8));
                dur.setLayoutParams(dp2);
                box.addView(dur);
            }
        }
        Bitmap cached = thumbCache.get(it.thumbFileId);
        if (cached != null) { iv.setImageBitmap(cached); ph.setVisibility(View.GONE); }
        else {
            // Full-card blurred poster from the minithumbnail right away
            // (center-crop fills the card); real thumbnail replaces it.
            if (it.miniThumb != null) {
                Bitmap mini = BitmapFactory.decodeByteArray(
                        it.miniThumb, 0, it.miniThumb.length);
                if (mini != null) {
                    iv.setImageBitmap(mini);
                    ph.setVisibility(View.GONE);
                }
            }
            if (it.thumbFileId != 0) loadThumb(it, iv, ph);
        }
        return box;
    }
    private void loadThumb(Item it, ImageView iv, TextView ph) {
        iv.setTag(ph);
        java.util.List<ImageView> waiters = thumbWaiters.get(it.thumbFileId);
        if (waiters == null) { waiters = new ArrayList<>(); thumbWaiters.put(it.thumbFileId, waiters); }
        waiters.add(iv);
        if (waiters.size() > 1) return; // download already in flight
        TdClient.send(new TdApi.DownloadFile(it.thumbFileId, 16, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    runOnUiThread(() -> applyThumb(f));
            }
        });
    }
    private void applyThumb(TdApi.File f) {
        if (f.local == null || f.local.path == null) return;
        Bitmap bmp = decodeSampledFile(f.local.path, 1200);
        if (bmp == null) return;
        if (thumbCache.size() > 90) thumbCache.clear();
        thumbCache.put(f.id, bmp);
        java.util.List<ImageView> waiters = thumbWaiters.remove(f.id);
        if (waiters != null) for (ImageView iv : waiters) {
            iv.setImageBitmap(bmp);
            if (iv.getTag() instanceof View) ((View) iv.getTag()).setVisibility(View.GONE);
        }
    }
    private Bitmap decodeSampledFile(String path, int maxDim) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        while (o.outWidth / sample > maxDim || o.outHeight / sample > maxDim) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, o2);
    }

    /** Explicit user export to Downloads/Nestnix (visible outside app). */
    private void exportToDownloads(Item it) {
        setStatus("Download হচ্ছে: " + it.name);
        downloading.add(it.fileId);
        Transfers.Entry te = Transfers.add(it.name, "download", it.size);
        te.fileId = it.fileId;
        te.onPause = () -> {
            send(new TdApi.CancelDownloadFile(it.fileId, false), r -> {});
            te.state = Transfers.PAUSED;
        };
        te.onResume = () -> {
            te.state = Transfers.ACTIVE;
            send(new TdApi.DownloadFile(it.fileId, 1, 0, 0, false), r -> {});
        };
        te.onCancel = () -> {
            send(new TdApi.CancelDownloadFile(it.fileId, false), r -> {});
            downloading.remove(it.fileId);
            Transfers.finish(te, Transfers.CANCELLED);
        };
        send(new TdApi.DownloadFile(it.fileId, 1, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    saveToDownloads(it, f.local.path);
            } else if (r instanceof TdApi.Error) {
                setStatus("Download error: " + ((TdApi.Error) r).message);
            }
        });
    }
    private void onFileUpdate(TdApi.File f) {
        Transfers.Entry te = Transfers.byFileId(f.id);
        if (te != null) {
            if ("upload".equals(te.kind) || "backup".equals(te.kind)) {
                if (f.remote != null) {
                    Transfers.progress(te, f.remote.uploadedSize);
                    if (f.remote.isUploadingCompleted)
                        Transfers.finish(te, Transfers.DONE);
                }
            } else if (f.local != null) {
                Transfers.progress(te, f.local.downloadedPrefixSize);
            }
            if ("transfers".equals(screen)) renderTransfers();
        }
        if (thumbWaiters.containsKey(f.id)
                && f.local != null && f.local.isDownloadingCompleted) {
            applyThumb(f);
            return;
        }
        Item off = offlineDownloading.get(f.id);
        if (off != null && f.local != null) {
            if (f.local.isDownloadingCompleted) {
                finishOffline(off, f.local.path);
            } else if (off.size > 0) {
                long now = System.currentTimeMillis();
                long[] prev = speedTrack.get(f.id);
                String speed = "";
                if (prev != null && now > prev[1]
                        && f.local.downloadedPrefixSize > prev[0]) {
                    double bps = (f.local.downloadedPrefixSize - prev[0])
                            * 1000.0 / (now - prev[1]);
                    long eta = bps > 1024
                            ? (off.size - f.local.downloadedPrefixSize) / (long) bps : 0;
                    speed = " • " + String.format(Locale.US, "%.1f MB/s", bps / 1048576.0)
                            + (eta > 0 ? " • বাকি ~" + eta + "s" : "");
                }
                speedTrack.put(f.id, new long[]{f.local.downloadedPrefixSize, now});
                setStatus("⬇ Offline: " + off.name + " • "
                        + (f.local.downloadedPrefixSize * 100 / off.size) + "%" + speed
                        + " • " + offlineDownloading.size() + " parallel");
            }
            return;
        }
        if (f.local != null && f.local.isDownloadingCompleted && downloading.contains(f.id)) {
            downloading.remove(f.id);
            for (Item it : items)
                if (it.fileId == f.id) { saveToDownloads(it, f.local.path); return; }
            for (Item it : allItems)
                if (it.fileId == f.id) { saveToDownloads(it, f.local.path); return; }
        }
    }
    private void saveToDownloads(Item it, String path) {
        new Thread(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, it.name);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/Nestnix");
                    Uri uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    try (InputStream in = new FileInputStream(path);
                         OutputStream out = getContentResolver().openOutputStream(uri)) {
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), "Nestnix");
                    dir.mkdirs();
                    try (InputStream in = new FileInputStream(path);
                         OutputStream out = new FileOutputStream(new File(dir, it.name))) {
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
                setStatus("✅ Downloaded: Downloads/Nestnix/" + it.name);
                toast("Download হয়েছে ✅");
            } catch (Exception e) {
                setStatus("Save failed: " + e.getMessage());
            }
        }).start();
    }

    // ---------- Folder / Photos / Account tabs ----------
    private void showFolderTab() {
        screen = "folders";
        currentFolder = null;
        showNav(true);
        root.removeAllViews();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = tv("Folder", 28, INK, true);
        h.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(h);
        TextView link = tv("🔗", 18, Color.WHITE, true);
        link.setBackground(rounded(BLUE, 999));
        link.setPadding(dp(16), dp(12), dp(16), dp(12));
        link.setOnClickListener(v -> promptAddChannel());
        if (false) link.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(T("🔗 Linked channels"))
                .setMessage(T("তুমি owner/admin এমন সব Telegram channel আর Saved Messages ")
                        + "এমনিতেই folder হিসেবে দেখা যাচ্ছে (🔗 চিহ্ন)। নতুন channel "
                        + "link করতে Telegram-এ নিজেকে admin করলেই হবে, তারপর Refresh।")
                .setPositiveButton(T("Refresh"), (d, w) -> loadFolders())
                .setNegativeButton(T("OK"), null).show());
        top.addView(link);
        TextView nw = tv("+ New", 16, Color.WHITE, true);
        nw.setBackground(rounded(BLUE, 999));
        nw.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
        nlp.setMargins(dp(10), 0, 0, 0);
        nw.setLayoutParams(nlp);
        nw.setOnClickListener(v -> promptNewFolder());
        top.addView(nw);
        root.addView(top);
        root.addView(statusView());
        EditText search = input(L("🔍 সব folder-এ search…", "🔍 Search files in all folders"),
                InputType.TYPE_CLASS_TEXT);
        root.addView(search);
        search.setOnEditorActionListener((v, a, e) -> {
            showLibrary("search", "🔍 " + search.getText().toString().trim(),
                    search.getText().toString().trim());
            return true;
        });
        // Date filter chips
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String[][] df = {{"all", "সব"}, {"today", "আজ"}, {"week", "সপ্তাহ"},
                {"month", "মাস"}, {"year", "বছর"}};
        for (String[] d : df) {
            TextView chip = tv(d[1], 13,
                    d[0].equals(dateFilter) ? Color.WHITE : INK, true);
            chip.setBackground(rounded(d[0].equals(dateFilter) ? BLUE : CARD_BG, 999));
            chip.setPadding(dp(14), dp(8), dp(14), dp(8));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
            cp.setMargins(0, dp(4), dp(8), dp(4));
            chip.setLayoutParams(cp);
            chip.setOnClickListener(v -> {
                dateFilter = d[0];
                toast("📅 Date filter: " + d[1]);
                showFolderTab();
            });
            chips.addView(chip);
        }
        root.addView(chips);
        if (!selected.isEmpty()) root.addView(selectionBar());
        LinearLayout tools = card(CARD_BG);
        tools.addView(libraryRow("🔒", "Private Vault",
                "PIN দিয়ে lock • long-press = PIN বদলাও", v -> openVault()));
        tools.addView(divider());
        java.util.List<OfflineStore.Entry> off = OfflineStore.list(this);
        tools.addView(libraryRow("⬇", "Offline files",
                off.size() + " files • " + humanSize(OfflineStore.totalSize(this)),
                v -> showOffline()));
        tools.addView(divider());
        tools.addView(libraryRow("🎵", "Music", "সব audio", v -> showLibrary("audio", "🎵 Music", "")));
        tools.addView(divider());
        int binCount = store.prefs().getStringSet("recycle", new HashSet<>()).size();
        tools.addView(libraryRow("🗑", "Recycle bin (" + binCount + ")",
                "মুছা file ফেরত আনা যায়", v -> showRecycle()));
        tools.addView(divider());
        tools.addView(libraryRow("⧉", "Duplicate files",
                "একই নাম+size-এর file খুঁজো", v -> showDuplicates()));
        tools.addView(divider());
        tools.addView(libraryRow("⭐", "Favourites", "star দেওয়া file",
                v -> showLibrary("starred", "⭐ Favourites", "")));
        root.addView(tools);
        List<Folder> visible = visibleFolders();
        sortFolders(visible);
        for (int i = 0; i < visible.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(folderCard(visible.get(i), i));
            if (i + 1 < visible.size()) row.addView(folderCard(visible.get(i + 1), i + 1));
            else {
                View sp = new View(this);
                sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1));
                row.addView(sp);
            }
            root.addView(row);
        }
        if (visible.isEmpty())
            root.addView(pillBtn(L("🔄 Refresh", "🔄 Refresh"), CARD_BG, INK, v -> loadFolders()));
    }
    private LinearLayout selectionBar() {
        LinearLayout bar = card(DARK);
        bar.addView(tv("☑ " + selected.size() + " selected", 16, Color.WHITE, true));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(selBtn("⬇ Offline", v -> {
            for (Item it : selectedItems()) makeOffline(it);
            selected.clear(); showFolderTab();
        }));
        row.addView(selBtn("📁 Move", v -> moveSelected()));
        row.addView(selBtn("📋 Copy", v -> copySelected()));
        row.addView(selBtn("🗜 ZIP", v -> zipSelected()));
        row.addView(selBtn("🗑 Bin", v -> {
            for (Item it : selectedItems()) setBinned(it, true);
            selected.clear(); showFolderTab();
        }));
        row.addView(selBtn("✕", v -> { selected.clear(); showFolderTab(); }));
        bar.addView(row);
        return bar;
    }
    private TextView selBtn(String s, View.OnClickListener l) {
        TextView t = tv(s, 14, Color.WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rounded(Color.parseColor("#2A3648"), 999));
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(dp(3), dp(8), dp(3), dp(2));
        t.setLayoutParams(p);
        t.setOnClickListener(l);
        return t;
    }
    private List<Item> selectedItems() {
        List<Item> out = new ArrayList<>();
        for (Item it : allItems)
            if (selected.contains(it.chatId + ":" + it.messageId)) out.add(it);
        for (Item it : items)
            if (selected.contains(it.chatId + ":" + it.messageId) && !out.contains(it))
                out.add(it);
        return out;
    }
    private void showPhotos() {
        screen = "photos";
        showNav(true);
        items.clear();
        Set<String> binned = store.prefs().getStringSet("recycle", new HashSet<>());
        for (Item i : allItems)
            if (("photo".equals(i.kind) || "video".equals(i.kind))
                    && !binned.contains(i.chatId + ":" + i.messageId)) items.add(i);
        root.removeAllViews();
        root.addView(badge("🖼️  Photos"));
        root.addView(heading("Photos\n", items.size() + " media", GREEN));
        root.addView(statusView());
        if (!statsLoaded) setStatus("এখনো সব folder লোড হয়নি — Home-এ Refresh করো।");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView slide = pillBtn("▶ Slideshow", BLUE, Color.WHITE, v -> startSlideshow());
        slide.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(slide);
        TextView cols = pillBtn("🧩 Columns: " + store.prefs().getInt("columns", 2),
                CARD_BG, INK, v -> {
                    int c = store.prefs().getInt("columns", 2);
                    store.prefs().edit().putInt("columns", c >= 4 ? 2 : c + 1).apply();
                    showPhotos();
                });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1);
        clp.setMargins(dp(10), dp(8), 0, dp(8));
        cols.setLayoutParams(clp);
        row.addView(cols);
        root.addView(row);
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
        renderItems("");
    }
    private void startSlideshow() {
        List<MediaActivity.Entry> playlist = new ArrayList<>();
        for (Item it : items) if ("photo".equals(it.kind)) playlist.add(entryOf(it));
        if (playlist.isEmpty()) { toast("Slideshow-এর ছবি নেই"); return; }
        MediaActivity.playlist = playlist;
        MediaActivity.startIndex = 0;
        MediaActivity.slideshow = true;
        startActivity(new Intent(this, MediaActivity.class));
    }

    // ---------- Folder menu / PIN / colour / rename ----------
    private void openFolderGated(Folder f) {
        String pinHash = store.prefs().getString("folderpin_" + f.chatId, null);
        if (pinHash == null) { openFolder(f); return; }
        EditText pin = pinInput("Folder PIN");
        new AlertDialog.Builder(this).setTitle(T("🔐 ") + f.title)
                .setMessage(T("এই folder-এ PIN দেওয়া আছে।"))
                .setView(pin)
                .setPositiveButton(T("খোলো"), (d, w) -> {
                    int sep = pinHash.indexOf(':');
                    String actual = pinHash(pinHash.substring(0, sep),
                            pin.getText().toString().trim());
                    if (actual.equals(pinHash.substring(sep + 1))) openFolder(f);
                    else toast("ভুল PIN ❌");
                })
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void folderMenu(Folder f) {
        boolean hasPin = store.prefs().getString("folderpin_" + f.chatId, null) != null;
        boolean isLinked = store.prefs().getStringSet("linked_ids", new HashSet<>())
                .contains(String.valueOf(f.chatId));
        java.util.List<String> optList = new ArrayList<>(java.util.Arrays.asList(
                "📂 Open", "✏️ Rename folder", "🎨 Folder colour",
                hasPin ? "🔐 Folder PIN সরাও" : "🔐 Folder PIN দাও",
                "⬆ Upload here", "▶ Slideshow (photos)",
                coverFile(f.chatId).exists()
                        ? "🖼️ Cover photo বদলাও" : "🖼️ Cover photo দাও"));
        if (coverFile(f.chatId).exists()) optList.add("🖼️ Cover photo সরাও");
        if (isLinked) optList.add("🔗 Link সরাও (channel থেকে বের হবে না)");
        String[] opts = optList.toArray(new String[0]);
        for (int i = 0; i < opts.length; i++) opts[i] = T(opts[i]);
        new AlertDialog.Builder(this).setTitle(f.title).setItems(opts, (d, w) -> {
            if (w == 0) openFolderGated(f);
            else if (w == 1) {
                EditText name = input("নতুন নাম", InputType.TYPE_CLASS_TEXT);
                name.setText(f.title.replace("🔗 ", ""));
                new AlertDialog.Builder(this).setTitle(T("Rename folder")).setView(name)
                        .setPositiveButton(T("Save"), (dd, ww) -> {
                            String n = name.getText().toString().trim();
                            if (n.isEmpty()) return;
                            send(new TdApi.SetChatTitle(f.chatId, n), r -> {
                                if (r instanceof TdApi.Error)
                                    toast("Rename হলো না: " + ((TdApi.Error) r).message);
                                else { toast("নাম বদলেছে ✅"); loadFolders(); }
                            });
                        }).setNegativeButton(T("Cancel"), null).show();
            } else if (w == 2) {
                String[] names = {"Ink", "Pink", "Grey", "Teal", "Amber", "Purple", "Blue", "Green"};
                new AlertDialog.Builder(this).setTitle(T("🎨 Folder colour"))
                        .setItems(names, (dd, ww) -> {
                            store.prefs().edit().putInt("foldercolor_" + f.chatId,
                                    FOLDER_COLORS[ww]).apply();
                            if ("folders".equals(screen)) showFolderTab(); else renderHome();
                        }).show();
            } else if (w == 3) {
                if (hasPin) {
                    store.prefs().edit().remove("folderpin_" + f.chatId).apply();
                    toast("Folder PIN সরানো হয়েছে");
                } else {
                    EditText pin = pinInput("নতুন folder PIN (4–6 সংখ্যা)");
                    new AlertDialog.Builder(this).setTitle(T("🔐 Folder PIN"))
                            .setView(pin)
                            .setPositiveButton(T("বসাও"), (dd, ww) -> {
                                String p = pin.getText().toString().trim();
                                if (!validPin(p)) { toast("PIN 4–6 সংখ্যা"); return; }
                                byte[] sb = new byte[8];
                                new SecureRandom().nextBytes(sb);
                                StringBuilder salt = new StringBuilder();
                                for (byte x : sb) salt.append(String.format(Locale.US, "%02x", x));
                                store.prefs().edit().putString("folderpin_" + f.chatId,
                                        salt + ":" + pinHash(salt.toString(), p)).apply();
                                toast("🔐 Folder PIN বসানো হয়েছে");
                            }).setNegativeButton(T("Cancel"), null).show();
                }
            } else if (w == 4) {
                currentFolder = f;
                pickFile();
            } else if (w == 5) {
                items.clear();
                for (Item it : allItems)
                    if (it.chatId == f.chatId) items.add(it);
                startSlideshow();
            } else if (opts[w].contains("Cover photo")
                    && (opts[w].contains("দাও") || opts[w].contains("বদলাও")
                        || opts[w].contains("Set") || opts[w].contains("Change"))) {
                pendingCoverChat = f.chatId;
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.setType("image/*");
                startActivityForResult(pick, PICK_COVER);
            } else if (opts[w].contains("Cover photo")) {
                coverFile(f.chatId).delete();
                toast(L("Cover photo সরানো হয়েছে","Cover photo removed"));
                if ("folders".equals(screen)) showFolderTab(); else renderHome();
            } else if (opts[w].contains("Link")) {
                Set<String> linked = new HashSet<>(store.prefs()
                        .getStringSet("linked_ids", new HashSet<>()));
                linked.remove(String.valueOf(f.chatId));
                store.prefs().edit().putStringSet("linked_ids", linked).apply();
                toast(L("🔗 Link সরানো হয়েছে — Telegram channel-এ তুমি আছোই",
                        "🔗 Link removed — you stay in the Telegram channel"));
                loadFolders();
            }
        }).show();
    }

    // ---------- Recycle bin / duplicates ----------
    private void setBinned(Item it, boolean bin) {
        Set<String> s = new HashSet<>(store.prefs().getStringSet("recycle", new HashSet<>()));
        String k = it.chatId + ":" + it.messageId;
        if (bin) { s.add(k); toast("🗑 Recycle bin-এ গেছে"); }
        else { s.remove(k); toast("♻️ ফেরত এসেছে"); }
        store.prefs().edit().putStringSet("recycle", s).apply();
        if ("recycle".equals(screen)) showRecycle(); else renderItems("");
    }
    private void deleteForever(Item it) {
        new AlertDialog.Builder(this).setTitle(T("চিরতরে মুছবে?"))
                .setMessage(it.name + " — Telegram থেকেও মুছে যাবে, ফেরত আসবে না।")
                .setPositiveButton(T("মুছো"), (d, w) ->
                        send(new TdApi.DeleteMessages(it.chatId,
                                new long[]{it.messageId}, true), r -> {
                            if (r instanceof TdApi.Error)
                                toast("মুছা গেল না: " + ((TdApi.Error) r).message);
                            else {
                                setBinned(it, false);
                                allItems.remove(it); items.remove(it);
                                toast("মুছে গেছে ⛔");
                                if ("recycle".equals(screen)) showRecycle();
                                else renderItems("");
                            }
                        }))
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void showRecycle() {
        screen = "recycle";
        showNav(true);
        items.clear();
        Set<String> binned = store.prefs().getStringSet("recycle", new HashSet<>());
        for (Item i : allItems)
            if (binned.contains(i.chatId + ":" + i.messageId)) items.add(i);
        root.removeAllViews();
        root.addView(badge("🗑  Recycle bin"));
        root.addView(heading("Recycle bin\n", items.size() + " files", ORANGE));
        root.addView(tv("Long-press করে Restore বা চিরতরে মুছো। Cloud-এর file এখনো আছে।",
                13, MUTED, false));
        root.addView(statusView());
        root.addView(pillBtn("⬅  Back to Folder", CARD_BG, INK, v -> showFolderTab()));
        renderItems("");
    }
    private void showDuplicates() {
        screen = "duplicates";
        showNav(true);
        items.clear();
        java.util.Map<String, List<Item>> groups = new java.util.HashMap<>();
        for (Item i : allItems)
            groups.computeIfAbsent(i.name.toLowerCase(Locale.ROOT) + "|" + i.size,
                    k -> new ArrayList<>()).add(i);
        for (List<Item> g : groups.values())
            if (g.size() > 1) items.addAll(g);
        root.removeAllViews();
        root.addView(badge("⧉  Duplicates"));
        root.addView(heading("Duplicate files\n", items.size() + " copies", PURPLE));
        root.addView(tv("একই নাম ও size-এর file। Long-press করে বাড়তিটা Recycle bin-এ পাঠাও।",
                13, MUTED, false));
        root.addView(statusView());
        root.addView(pillBtn("⬅  Back to Folder", CARD_BG, INK, v -> showFolderTab()));
        renderItems("");
    }

    // ---------- Tags / rename / share / move ----------
    private void editTags(Item it) {
        String k = "tags_" + it.chatId + "_" + it.messageId;
        EditText e = input("যেমন: family, trip, work", InputType.TYPE_CLASS_TEXT);
        e.setText(store.prefs().getString(k, ""));
        new AlertDialog.Builder(this).setTitle(T("🏷 Tags — ") + it.name).setView(e)
                .setPositiveButton(T("Save"), (d, w) -> {
                    store.prefs().edit().putString(k, e.getText().toString().trim()).apply();
                    toast("🏷 Tag save হয়েছে — search-এ tag লিখলেই পাবে");
                }).setNegativeButton(T("Cancel"), null).show();
    }
    /** Real rename in Telegram: download, re-upload as document with the
     *  new filename into the same folder, then delete the original.
     *  (Telegram has no rename API; photo/video become documents.) */
    private void renameItem(Item it) {
        EditText e = input("নতুন নাম", InputType.TYPE_CLASS_TEXT);
        e.setText(it.name);
        new AlertDialog.Builder(this).setTitle(T("✏️ Rename"))
                .setView(e)
                .setMessage(T("নামটা Telegram-এই বদলাবে — file-টা নতুন নামে আবার "
                        + "upload হয়ে পুরনোটা মুছে যাবে। Photo/video document "
                        + "হিসেবে থাকবে।"))
                .setPositiveButton(T("Save"), (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty() || n.equals(it.name)) return;
                    if (!n.contains(".") && it.name.contains("."))
                        n = n + it.name.substring(it.name.lastIndexOf('.'));
                    final String newName = n;
                    toast(L("✏️ Rename হচ্ছে…","✏️ Renaming…"));
                    downloadToCache(it, src -> {
                        File renamed = new File(getCacheDir(),
                                "rn_" + System.currentTimeMillis());
                        renamed.mkdirs();
                        File dest = new File(renamed, new File(newName).getName());
                        new Thread(() -> {
                            try (InputStream in = new FileInputStream(src);
                                 OutputStream out = new FileOutputStream(dest)) {
                                byte[] buf = new byte[65536]; int k;
                                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
                            } catch (Exception ex) {
                                toast("Rename failed: " + ex.getMessage());
                                return;
                            }
                            Folder folder = folderById(it.chatId);
                            if (folder == null) { toast("Folder নেই"); return; }
                            uploadTracked(folder, dest, newName, ok -> {
                                if (!ok) return;
                                send(new TdApi.DeleteMessages(it.chatId,
                                        new long[]{it.messageId}, true), dr -> {});
                                store.prefs().edit().remove("rename_"
                                        + it.chatId + "_" + it.messageId).apply();
                                it.name = newName;
                                toast(L("✏️ Telegram-এ নাম বদলেছে ✅",
                                        "✏️ Renamed in Telegram ✅"));
                                loadFiles();
                            });
                        }).start();
                    });
                }).setNegativeButton(T("Cancel"), null).show();
    }
    private void copyMessageLink(Item it) {
        send(new TdApi.GetMessageLink(it.chatId, it.messageId, 0, 0, "", false, false), r -> {
            if (r instanceof TdApi.MessageLink) {
                String link = ((TdApi.MessageLink) r).link;
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("Nestnix link", link));
                toast("🔗 Link copy হয়েছে");
            } else toast("এই file-এর link হয় না (private folder)");
        });
    }
    private void shareFile(Item it) {
        toast("Share-এর জন্য file প্রস্তুত হচ্ছে…");
        TransferService.start(this, "📤 Share: " + it.name);
        send(new TdApi.DownloadFile(it.fileId, 16, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    doShare(it, f.local.path);
            } else if (r instanceof TdApi.Error) {
                TransferService.stop(this);
                toast("Share হলো না: " + ((TdApi.Error) r).message);
            }
        });
        // Completion may arrive via UpdateFile; poll briefly.
        new Thread(() -> {
            for (int i = 0; i < 120; i++) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                final boolean[] done = {false};
                TdClient.send(new TdApi.GetFile(it.fileId), r -> {
                    if (r instanceof TdApi.File) {
                        TdApi.File f = (TdApi.File) r;
                        if (f.local != null && f.local.isDownloadingCompleted) {
                            done[0] = true;
                            runOnUiThread(() -> doShare(it, f.local.path));
                        }
                    }
                });
                if (done[0]) return;
            }
        }).start();
    }
    private boolean shareDone = false;
    private void doShare(Item it, String path) {
        if (shareDone) return;
        shareDone = true;
        TransferService.stop(this);
        new Thread(() -> {
            try {
                File dir = new File(getCacheDir(), "share");
                dir.mkdirs();
                File dest = new File(dir, new File(it.name).getName());
                try (InputStream in = new FileInputStream(path);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                runOnUiThread(() -> {
                    shareDone = false;
                    Uri uri = Uri.parse("content://com.eshan.nestnix.share/"
                            + Uri.encode(dest.getName()));
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType(it.mime == null ? "*/*" : it.mime);
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "Share " + it.name));
                });
            } catch (Exception e) {
                shareDone = false;
                toast("Share failed: " + e.getMessage());
            }
        }).start();
    }
    /** Move/copy target picker: own folders + Saved Messages + linked
     *  channels + Private Vault. */
    private List<Folder> moveTargets() {
        List<Folder> out = visibleFolders();
        Folder v = vaultFolder();
        if (v != null) out.add(v);
        return out;
    }
    private void moveItem(Item it, Folder target) {
        moveOrCopy(java.util.Collections.singletonList(it), target, true);
    }
    private void moveSelected() {
        moveOrCopy(selectedItems(), null, true);
    }
    /** Move = forward-copy first; original deleted ONLY after the copy
     *  succeeds. Copy = forward only. Reports success/failure count. */
    private void moveOrCopy(List<Item> sel, Folder target, boolean move) {
        if (sel.isEmpty()) return;
        if (target == null) {
            List<Folder> targets = moveTargets();
            String[] names = new String[targets.size()];
            for (int i = 0; i < targets.size(); i++) names[i] = targets.get(i).title;
            new AlertDialog.Builder(this)
                    .setTitle((move ? "📁 " : "📋 ") + sel.size()
                            + T(move ? " file কোন folder-এ move করবে?"
                                     : " file কোন folder-এ copy করবে?"))
                    .setItems(names, (d, w) -> {
                        Folder t = targets.get(w);
                        if (isVault(t) && vaultPinSet())
                            askVaultPin(() -> moveOrCopy(sel, t, move));
                        else moveOrCopy(sel, t, move);
                    }).show();
            return;
        }
        List<Item> todo = new ArrayList<>();
        for (Item it : sel) if (it.chatId != target.chatId) todo.add(it);
        if (todo.isEmpty()) {
            toast(L("File-গুলো ওই folder-এই আছে","Files are already in that folder"));
            return;
        }
        TransferService.start(this, (move ? "📁 Move " : "📋 Copy ")
                + todo.size() + " files");
        setStatus((move ? "📁 Move হচ্ছে: " : "📋 Copy হচ্ছে: ")
                + todo.size() + " files → " + target.title);
        final int[] ok = {0}, fail = {0}, pending = {todo.size()};
        for (Item it : todo) {
            send(new TdApi.ForwardMessages(target.chatId, null, it.chatId,
                    new long[]{it.messageId}, null, true, false), r -> {
                boolean success = r instanceof TdApi.Messages
                        && ((TdApi.Messages) r).messages.length > 0
                        && ((TdApi.Messages) r).messages[0] != null;
                if (success) {
                    ok[0]++;
                    if (move) {
                        // Original deleted only now, after copy succeeded.
                        send(new TdApi.DeleteMessages(it.chatId,
                                new long[]{it.messageId}, true), dr -> {});
                        allItems.remove(it); items.remove(it);
                    }
                } else {
                    fail[0]++;
                }
                if (--pending[0] == 0) {
                    TransferService.stop(this);
                    selected.clear();
                    String msg = (move ? "📁 Move: " : "📋 Copy: ")
                            + ok[0] + L(" হয়েছে"," done")
                            + (fail[0] > 0 ? ", " + fail[0]
                                    + L(" হয়নি (ওই folder-এ লেখার "
                                            + "permission নাও থাকতে পারে)",
                                        " failed (may lack write permission "
                                            + "in that folder)") : "")
                            + " → " + target.title;
                    toast(msg);
                    setStatus(msg);
                    renderItems("");
                } else {
                    setStatus((move ? "📁 Move: " : "📋 Copy: ")
                            + ok[0] + "/" + todo.size());
                }
            });
        }
    }
    private void moveToVault(Item it) {
        Folder v = vaultFolder();
        if (v == null) { toast("আগে Private Vault বানাও (Folder tab)"); return; }
        Runnable go = () -> moveItem(it, v);
        if (vaultPinSet()) askVaultPin(go); else go.run();
    }

    // ---------- ZIP / editor / upload local ----------
    private void uploadLocalFile(Folder folder, File file) {
        uploadTracked(folder, file, file.getName(), ok -> {});
    }
    private void downloadToCache(Item it, java.util.function.Consumer<File> cb) {
        TransferService.start(this, "⬇ " + it.name);
        new Thread(() -> {
            TdClient.send(new TdApi.DownloadFile(it.fileId, 16, 0, 0, true), r -> {
                TransferService.stop(this);
                runOnUiThread(() -> {
                    if (r instanceof TdApi.File
                            && ((TdApi.File) r).local != null
                            && ((TdApi.File) r).local.isDownloadingCompleted)
                        cb.accept(new File(((TdApi.File) r).local.path));
                    else toast("Download হলো না");
                });
            });
        }).start();
    }
    private void editPhoto(Item it) {
        OfflineStore.Entry off = OfflineStore.get(this,
                OfflineStore.key(it.chatId, it.messageId));
        if (off != null) {
            currentFolder = folderById(it.chatId);
            Intent i = new Intent(this, EditorActivity.class);
            i.putExtra("path", OfflineStore.fileOf(this, off).getAbsolutePath());
            startActivityForResult(i, EDIT_PHOTO);
            return;
        }
        downloadToCache(it, f -> {
            currentFolder = folderById(it.chatId);
            Intent i = new Intent(this, EditorActivity.class);
            i.putExtra("path", f.getAbsolutePath());
            startActivityForResult(i, EDIT_PHOTO);
        });
    }
    private Folder folderById(long chatId) {
        for (Folder f : folders) if (f.chatId == chatId) return f;
        return currentFolder;
    }
    private void zipSelected() {
        List<Item> sel = selectedItems();
        if (sel.isEmpty()) return;
        Folder target = currentFolder != null ? currentFolder
                : (visibleFolders().isEmpty() ? null : visibleFolders().get(0));
        if (target == null) { toast("Folder নেই"); return; }
        toast("🗜 ZIP বানানো হচ্ছে…");
        new Thread(() -> {
            try {
                File zip = new File(getCacheDir(),
                        "nestnix_" + System.currentTimeMillis() + ".zip");
                java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                        new FileOutputStream(zip));
                for (Item it : sel) {
                    File src = downloadSync(it);
                    if (src == null) continue;
                    zos.putNextEntry(new java.util.zip.ZipEntry(
                            new File(it.name).getName()));
                    try (InputStream in = new FileInputStream(src)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                    }
                    zos.closeEntry();
                }
                zos.close();
                runOnUiThread(() -> {
                    selected.clear();
                    uploadLocalFile(target, zip);
                });
            } catch (Exception e) {
                toast("ZIP failed: " + e.getMessage());
            }
        }).start();
    }
    /** Blocking TDLib download (background thread only). */
    private File downloadSync(Item it) {
        final File[] out = {null};
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        TdClient.send(new TdApi.DownloadFile(it.fileId, 16, 0, 0, true), r -> {
            if (r instanceof TdApi.File && ((TdApi.File) r).local != null
                    && ((TdApi.File) r).local.isDownloadingCompleted)
                out[0] = new File(((TdApi.File) r).local.path);
            latch.countDown();
        });
        try { latch.await(10, java.util.concurrent.TimeUnit.MINUTES); }
        catch (InterruptedException ignored) {}
        return out[0];
    }
    private void extractZip(Item it) {
        Folder target = folderById(it.chatId);
        toast("🗜 ZIP খোলা হচ্ছে…");
        new Thread(() -> {
            File src = downloadSync(it);
            if (src == null) { toast("ZIP download হলো না"); return; }
            try {
                java.util.zip.ZipFile zf = new java.util.zip.ZipFile(src);
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                int count = 0;
                while (en.hasMoreElements()) {
                    java.util.zip.ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String safe = new File(e.getName()).getName();
                    File out = new File(getCacheDir(),
                            "unz_" + System.currentTimeMillis() + "_" + safe);
                    try (InputStream in = zf.getInputStream(e);
                         OutputStream os = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    count++;
                    final File f = out;
                    runOnUiThread(() -> uploadLocalFile(target, f));
                }
                zf.close();
                toast("🗜 " + count + " file ZIP থেকে upload হচ্ছে");
            } catch (Exception e) {
                toast("ZIP খোলা গেল না: " + e.getMessage());
            }
        }).start();
    }

    // ---------- Account: app lock / analysis / free-up ----------
    private LinearLayout appLockCard() {
        LinearLayout c = card(CARD_BG);
        c.addView(tv("🔐 App lock", 19, INK, true));
        boolean on = LockActivity.lockOn(this);
        c.addView(tv(on ? "On. ভুল PIN দিলে calculator খুলবে।"
                        : "Off. PIN দিয়ে পুরো app lock করো।",
                13, MUTED, false));
        if (on) {
            c.addView(pillBtn("Change PIN", BLUE, Color.WHITE, v -> promptAppPin()));
            c.addView(lockToggle("👆 Unlock with fingerprint", "applock_fingerprint"));
            c.addView(lockToggle("📸 Take a photo on a wrong PIN", "applock_photo"));
            int n = LockActivity.wrongCount(this);
            c.addView(libraryRow("🖼️", "Wrong-PIN photos (" + n + ")",
                    "শুধু app-এর ভেতরে", v -> showWrongPhotos()));
            c.addView(divider());
            c.addView(libraryRow("📷", "Test the camera", "একটা test ছবি তোলো",
                    v -> {
                        if (checkSelfPermission(Manifest.permission.CAMERA)
                                != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{Manifest.permission.CAMERA},
                                    REQ_CAMERA);
                        } else {
                            LockActivity.capturePhoto(this);
                            toast("📷 Test ছবি তোলা হচ্ছে…");
                        }
                    }));
            TextView off = tv("Turn off lock", 15, Color.parseColor("#D92D20"), true);
            off.setPadding(0, dp(12), 0, dp(4));
            off.setOnClickListener(v -> {
                store.prefs().edit().putBoolean("applock_on", false).apply();
                LockActivity.unlockedThisProcess = true;
                toast("App lock বন্ধ");
                renderSettings();
            });
            c.addView(off);
        } else {
            c.addView(pillBtn("🔐 Set PIN & turn on", BLUE, Color.WHITE,
                    v -> promptAppPin()));
        }
        return c;
    }
    private LinearLayout lockToggle(String title, String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView t = tv(title, 15, INK, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(t);
        Switch sw = new Switch(this);
        sw.setChecked(store.prefs().getBoolean(key, false));
        sw.setOnCheckedChangeListener((v, on) -> {
            store.prefs().edit().putBoolean(key, on).apply();
            if (on && "applock_photo".equals(key)
                    && checkSelfPermission(Manifest.permission.CAMERA)
                            != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        });
        row.addView(sw);
        return row;
    }
    private void promptAppPin() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText first = pinInput("নতুন PIN (4–6 সংখ্যা)");
        EditText again = pinInput("আবার একই PIN");
        box.addView(first); box.addView(again);
        new AlertDialog.Builder(this).setTitle(T("🔐 App lock PIN"))
                .setMessage(T("ভুল PIN দিলে calculator খুলবে। PIN ভুলে গেলে ")
                        + "app data clear ছাড়া উপায় নেই — মনে রেখো।")
                .setView(box)
                .setPositiveButton(T("বসাও"), (d, w) -> {
                    String a = first.getText().toString().trim();
                    if (!validPin(a)) { toast("PIN 4–6 সংখ্যা"); return; }
                    if (!a.equals(again.getText().toString().trim())) {
                        toast("দুই PIN মিলল না"); return;
                    }
                    LockActivity.setPin(this, a);
                    LockActivity.unlockedThisProcess = true;
                    toast("🔐 App lock চালু");
                    renderSettings();
                }).setNegativeButton(T("Cancel"), null).show();
    }
    private void showWrongPhotos() {
        screen = "wrongphotos";
        showNav(true);
        root.removeAllViews();
        root.addView(badge("📸  Wrong-PIN photos"));
        File[] files = LockActivity.wrongDir(this).listFiles();
        root.addView(heading("Wrong-PIN\n",
                (files == null ? 0 : files.length) + " photos", ORANGE));
        root.addView(statusView());
        if (files != null) {
            java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : files) {
                LinearLayout row = card(CARD_BG);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageBitmap(BitmapFactory.decodeFile(f.getAbsolutePath()));
                iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                iv.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
                row.addView(iv);
                TextView t = tv(new SimpleDateFormat("dd MMM yyyy, hh:mm a",
                        Locale.getDefault()).format(new Date(f.lastModified())),
                        14, INK, true);
                t.setPadding(dp(14), 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                row.addView(t);
                TextView del = tv("🗑", 18, MUTED, false);
                del.setOnClickListener(v -> { f.delete(); showWrongPhotos(); });
                row.addView(del);
                root.addView(row);
            }
        }
        root.addView(pillBtn("⬅  Back to Account", CARD_BG, INK, v -> renderSettings()));
    }
    private LinearLayout storageAnalysisCard() {
        LinearLayout c = card(CARD_BG);
        c.addView(tv("📊 Storage analysis", 19, INK, true));
        c.addView(tv("মোট " + humanSize(totalSize()) + " • " + allItems.size()
                + " files (প্রতি folder-এর সর্বশেষ 100 file ধরে)", 13, MUTED, false));
        List<Folder> fs = visibleFolders();
        fs.sort((a, b) -> Long.compare(b.size, a.size));
        long max = 1;
        for (Folder f : fs) max = Math.max(max, f.size);
        for (Folder f : fs) {
            c.addView(tv(f.title + " — " + humanSize(f.size)
                    + " (" + Math.max(0, f.count) + " files)", 13, INK, false));
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setLayoutParams(lp(-1, dp(8), 2, 8));
            View seg = new View(this);
            seg.setBackground(rounded(BLUE, 999));
            seg.setLayoutParams(new LinearLayout.LayoutParams(0, dp(8),
                    Math.max(1f, f.size * 100f / max)));
            bar.addView(seg);
            View rest = new View(this);
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, dp(8),
                    Math.max(0f, 100f - f.size * 100f / max)));
            bar.addView(rest);
            c.addView(bar);
        }
        c.addView(pillBtn("🧹 Free up space (backed-up local copy মুছো)",
                CHIP_BG, INK, v -> freeUpSpace()));
        return c;
    }
    /** Delete phone copies that Auto Backup already uploaded. Uses the
     *  system delete-confirmation on Android 11+. */
    private void freeUpSpace() {
        new Thread(() -> {
            Set<String> done = AutoBackup.doneKeys(this);
            List<Uri> uris = new ArrayList<>();
            long bytes = 0;
            String[] proj = {MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DATE_MODIFIED};
            for (Uri base : new Uri[]{MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI}) {
                try (Cursor cur = getContentResolver().query(base, proj, null, null, null)) {
                    if (cur == null) continue;
                    while (cur.moveToNext()) {
                        long id = cur.getLong(0);
                        long size = cur.getLong(1);
                        String path = cur.getString(2);
                        long mod = cur.getLong(3);
                        for (String src : new String[]{AutoBackup.SRC_CAMERA,
                                AutoBackup.SRC_SCREENSHOTS, AutoBackup.SRC_WHATSAPP}) {
                            if (done.contains(src + "|ms:images:" + id + "|" + size + "|" + mod)
                                    || done.contains(src + "|ms:video:" + id + "|" + size + "|" + mod)) {
                                uris.add(Uri.withAppendedPath(base, String.valueOf(id)));
                                bytes += size;
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
            final long totalBytes = bytes;
            runOnUiThread(() -> {
                if (uris.isEmpty()) {
                    toast("মুছার মতো backed-up local copy পাওয়া যায়নি");
                    return;
                }
                new AlertDialog.Builder(this).setTitle(T("🧹 Free up space"))
                        .setMessage(uris.size() + " file (" + humanSize(totalBytes)
                                + ") ইতিমধ্যে backup হয়ে গেছে। ফোনের copy মুছবে? "
                                + "Cloud-এর copy থাকবে।")
                        .setPositiveButton(T("মুছো"), (d, w) -> {
                            if (Build.VERSION.SDK_INT >= 30) {
                                try {
                                    android.app.PendingIntent pi = MediaStore
                                            .createDeleteRequest(getContentResolver(), uris);
                                    startIntentSenderForResult(pi.getIntentSender(),
                                            48, null, 0, 0, 0);
                                } catch (Exception e) {
                                    toast("Delete হলো না: " + e.getMessage());
                                }
                            } else {
                                int n = 0;
                                for (Uri u : uris)
                                    try { n += getContentResolver().delete(u, null, null); }
                                    catch (Exception ignored) {}
                                toast(n + " file মুছেছে 🧹");
                            }
                        }).setNegativeButton(T("Cancel"), null).show();
            });
        }).start();
    }

    // ---------- Phase 2: covers / transfers / channel link / copy ----------
    private File coverFile(long chatId) {
        File dir = new File(getFilesDir(), "covers");
        dir.mkdirs();
        return new File(dir, chatId + ".jpg");
    }
    private void saveCover(long chatId, Uri uri) {
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                Bitmap bmp = BitmapFactory.decodeStream(in);
                if (bmp == null) { toast(L("ছবি খোলা গেল না","Could not open photo")); return; }
                int max = 900;
                if (bmp.getWidth() > max || bmp.getHeight() > max) {
                    float scale = Math.min((float) max / bmp.getWidth(),
                            (float) max / bmp.getHeight());
                    bmp = Bitmap.createScaledBitmap(bmp,
                            Math.max(1, (int) (bmp.getWidth() * scale)),
                            Math.max(1, (int) (bmp.getHeight() * scale)), true);
                }
                try (OutputStream out = new FileOutputStream(coverFile(chatId))) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
                }
                runOnUiThread(() -> {
                    toast(L("🖼️ Cover photo বসানো হয়েছে","🖼️ Cover photo set"));
                    if ("folders".equals(screen)) showFolderTab(); else renderHome();
                });
            } catch (Exception e) {
                toast("Cover failed: " + e.getMessage());
            }
        }).start();
    }

    /** Upload with live speed/ETA in Transfers; pause cancels the TDLib
     *  upload, resume re-sends the same local file. */
    private void uploadTracked(Folder folder, File file, String name,
                               java.util.function.Consumer<Boolean> done) {
        Transfers.Entry te = Transfers.add(name, "upload", file.length());
        TransferService.start(this, "⬆ Upload: " + name);
        final long[] msgId = {0};
        Runnable sendIt = () -> {
            TdApi.InputMessageContent content = new TdApi.InputMessageDocument(
                    new TdApi.InputDocument(
                            new TdApi.InputFileLocal(file.getAbsolutePath()), null, true),
                    new TdApi.FormattedText(name, new TdApi.TextEntity[0]));
            send(new TdApi.SendMessage(folder.chatId, null, null, null, null, content), r -> {
                if (r instanceof TdApi.Error) {
                    Transfers.finish(te, Transfers.FAILED);
                    TransferService.stop(this);
                    setStatus("Upload error: " + ((TdApi.Error) r).message);
                    done.accept(false);
                } else if (r instanceof TdApi.Message) {
                    TdApi.Message m = (TdApi.Message) r;
                    msgId[0] = m.id;
                    if (m.content instanceof TdApi.MessageDocument)
                        te.fileId = ((TdApi.MessageDocument) m.content).document.document.id;
                    toast("Upload শুরু হয়েছে ⬆️");
                    setStatus(L("Upload হচ্ছে… Transfers-এ speed দেখো।",
                            "Uploading… see speed in Transfers."));
                    // Completion: poll the file until upload finishes.
                    new Thread(() -> {
                        for (int i = 0; i < 3600; i++) {
                            if (te.state == Transfers.CANCELLED
                                    || te.state == Transfers.PAUSED) return;
                            try { Thread.sleep(1000); } catch (Exception e) { return; }
                            final boolean[] fin = {false};
                            TdClient.send(new TdApi.GetFile(te.fileId), fr -> {
                                if (fr instanceof TdApi.File) {
                                    TdApi.File f = (TdApi.File) fr;
                                    if (f.remote != null) {
                                        Transfers.progress(te, f.remote.uploadedSize);
                                        if (f.remote.isUploadingCompleted) fin[0] = true;
                                    }
                                }
                            });
                            if (fin[0]) {
                                Transfers.finish(te, Transfers.DONE);
                                TransferService.stop(this);
                                runOnUiThread(() -> done.accept(true));
                                return;
                            }
                        }
                    }).start();
                }
            });
        };
        te.onPause = () -> {
            if (te.fileId != 0)
                send(new TdApi.CancelDownloadFile(te.fileId, false), r -> {});
            if (msgId[0] != 0)
                send(new TdApi.DeleteMessages(folder.chatId,
                        new long[]{msgId[0]}, true), r -> {});
            te.state = Transfers.PAUSED;
            te.bps = 0;
        };
        te.onResume = () -> {
            te.state = Transfers.ACTIVE;
            te.done = 0; te.lastDone = 0; te.lastTime = 0;
            sendIt.run();
        };
        te.onCancel = () -> {
            if (te.fileId != 0)
                send(new TdApi.CancelDownloadFile(te.fileId, false), r -> {});
            if (msgId[0] != 0)
                send(new TdApi.DeleteMessages(folder.chatId,
                        new long[]{msgId[0]}, true), r -> {});
            Transfers.finish(te, Transfers.CANCELLED);
            TransferService.stop(this);
        };
        sendIt.run();
    }

    private void showTransfers() {
        screen = "transfers";
        showNav(true);
        root.removeAllViews();
        root.addView(badge("⇅  Transfers"));
        root.addView(heading("Transfers\n",
                Transfers.activeCount() + L(" চলছে"," active"), BLUE));
        root.addView(statusView());
        root.addView(pillBtn(L("🧹 শেষ হওয়াগুলো সরাও","🧹 Clear finished"),
                CARD_BG, MUTED, v -> { Transfers.clearFinished(); showTransfers(); }));
        root.addView(pillBtn("⬅  Back to Account", CARD_BG, INK,
                v -> renderSettings()));
        renderTransfers();
        // Live refresh while this screen is open.
        new Thread(() -> {
            while ("transfers".equals(screen)) {
                try { Thread.sleep(700); } catch (Exception e) { return; }
                if (Transfers.activeCount() > 0)
                    runOnUiThread(this::renderTransfers);
            }
        }).start();
    }
    private void renderTransfers() {
        if (!"transfers".equals(screen)) return;
        for (int i = root.getChildCount() - 1; i >= 0; i--)
            if ("transfer".equals(root.getChildAt(i).getTag())) root.removeViewAt(i);
        java.util.List<Transfers.Entry> list = Transfers.all();
        if (list.isEmpty()) {
            LinearLayout empty = card(CARD_BG);
            empty.setTag("transfer");
            empty.addView(tv(L("কোনো transfer নেই। Upload/download শুরু করলে "
                    + "এখানে speed আর বাকি সময় দেখা যাবে।",
                    "No transfers yet. Start an upload/download to see "
                    + "speed and ETA here."), 14, MUTED, false));
            root.addView(empty);
            return;
        }
        for (Transfers.Entry e : list) {
            LinearLayout c = card(CARD_BG);
            c.setTag("transfer");
            String icon = "upload".equals(e.kind) || "backup".equals(e.kind)
                    ? "⬆" : "⬇";
            TextView name = tv(icon + " " + e.name, 15, INK, true);
            name.setMaxLines(2);
            c.addView(name);
            int pct = e.percent();
            StringBuilder sub = new StringBuilder(e.stateLabel());
            if (pct >= 0) sub.append(" • ").append(pct).append("%");
            sub.append(" • ").append(humanSize(e.done));
            if (e.total > 0) sub.append(" / ").append(humanSize(e.total));
            if (e.state == Transfers.ACTIVE && e.bps > 0) {
                sub.append(" • ").append(String.format(Locale.US, "%.1f MB/s",
                        e.bps / 1048576.0));
                long eta = e.etaSeconds();
                if (eta > 0) sub.append(L(" • বাকি ~"," • ~")).append(eta).append("s");
            }
            c.addView(tv(sub.toString(), 13, MUTED, false));
            // Progress bar
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setLayoutParams(lp(-1, dp(8), 6, 4));
            View fill = new View(this);
            fill.setBackground(rounded(e.state == Transfers.FAILED
                    ? Color.parseColor("#E5484D") : BLUE, 999));
            fill.setLayoutParams(new LinearLayout.LayoutParams(0, dp(8),
                    Math.max(0.02f, pct < 0 ? 0.05f : pct / 100f)));
            View rest = new View(this);
            rest.setBackground(rounded(CHIP_BG, 999));
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, dp(8),
                    Math.max(0.02f, 1f - (pct < 0 ? 0.05f : pct / 100f))));
            bar.addView(fill); bar.addView(rest);
            c.addView(bar);
            if (e.state == Transfers.ACTIVE || e.state == Transfers.QUEUED
                    || e.state == Transfers.PAUSED) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                if (e.state == Transfers.PAUSED && e.onResume != null)
                    row.addView(selBtn(L("▶ Resume","▶ Resume"),
                            v -> { e.onResume.run(); renderTransfers(); }));
                else if (e.onPause != null)
                    row.addView(selBtn(L("⏸ Pause","⏸ Pause"),
                            v -> { e.onPause.run(); renderTransfers(); }));
                if (e.onCancel != null)
                    row.addView(selBtn(L("⛔ Cancel","⛔ Cancel"),
                            v -> { e.onCancel.run(); renderTransfers(); }));
                c.addView(row);
            }
            root.addView(c);
        }
    }

    // ---------- Add channel by link / username ----------
    private void promptAddChannel() {
        EditText e = input("t.me/username  •  @username  •  t.me/+invite",
                InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this)
                .setTitle(T("🔗 Channel যোগ করো"))
                .setMessage(T("Public বা private — link/username দাও। Private "
                        + "channel-এর জন্য invite link লাগবে, অথবা তুমি "
                        + "আগে থেকেই member থাকতে হবে।"))
                .setView(e)
                .setPositiveButton(T("যোগ করো"), (d, w) ->
                        addChannelByLink(e.getText().toString().trim()))
                .setNegativeButton(T("Cancel"), null).show();
    }
    private void addChannelByLink(String raw) {
        if (raw == null || raw.isEmpty()) return;
        String s = raw.trim();
        // Invite links: t.me/+hash or t.me/joinchat/hash
        String invite = null;
        if (s.contains("t.me/+")) invite = s.substring(s.indexOf("t.me/+") + 5);
        else if (s.contains("joinchat/"))
            invite = "https://t.me/joinchat/"
                    + s.substring(s.indexOf("joinchat/") + 9);
        if (invite != null) {
            String link = invite.startsWith("http") ? invite
                    : "https://t.me/+" + invite.split("[/?#]")[0];
            setStatus(L("Invite link যাচাই হচ্ছে…","Checking invite link…"));
            send(new TdApi.CheckChatInviteLink(link), r -> {
                if (r instanceof TdApi.ChatInviteLinkInfo) {
                    TdApi.ChatInviteLinkInfo info = (TdApi.ChatInviteLinkInfo) r;
                    if (info.chatId != 0) { linkChannel(info.chatId, info.title); return; }
                    new AlertDialog.Builder(this)
                            .setTitle("🔗 " + info.title)
                            .setMessage(T("এই private channel-এ join করে "
                                    + "Nestnix-এ folder হিসেবে যোগ করবে? "
                                    + "Member সংখ্যা: ") + info.memberCount)
                            .setPositiveButton(T("Join করে যোগ করো"), (d, w) ->
                                    send(new TdApi.JoinChatByInviteLink(link), jr -> {
                                        if (jr instanceof TdApi.Chat)
                                            linkChannel(((TdApi.Chat) jr).id,
                                                    ((TdApi.Chat) jr).title);
                                        else if (jr instanceof TdApi.Error)
                                            toast(L("Join হলো না: ","Join failed: ")
                                                    + ((TdApi.Error) jr).message);
                                    }))
                            .setNegativeButton(T("Cancel"), null).show();
                } else if (r instanceof TdApi.Error) {
                    toast(L("Invite link কাজ করছে না — link-টা ঠিক আছে কিনা "
                            + "দেখো, অথবা channel-এর admin-এর কাছ থেকে "
                            + "নতুন invite link নাও।",
                            "Invite link does not work — check the link or "
                            + "ask the channel admin for a new invite."));
                }
            });
            return;
        }
        // Public username: @name, t.me/name, telegram.me/name, bare name
        String user = s.replace("https://", "").replace("http://", "")
                .replace("www.", "").replace("t.me/", "")
                .replace("telegram.me/", "").replace("@", "")
                .split("[/?#]")[0].trim();
        if (user.isEmpty()) { toast(L("সঠিক link/username দাও",
                "Enter a valid link/username")); return; }
        setStatus(L("Channel খোঁজা হচ্ছে: @","Searching channel: @") + user);
        send(new TdApi.SearchPublicChat(user), r -> {
            if (r instanceof TdApi.Chat) {
                TdApi.Chat c = (TdApi.Chat) r;
                if (c.type instanceof TdApi.ChatTypeSupergroup
                        && ((TdApi.ChatTypeSupergroup) c.type).isChannel) {
                    linkChannel(c.id, c.title);
                } else {
                    toast(L("এটা channel না — শুধু channel যোগ করা যায়।",
                            "That is not a channel — only channels can be added."));
                }
            } else {
                toast(L("Channel পাওয়া যায়নি। Private channel হলে invite "
                        + "link (t.me/+...) দাও, অথবা আগে Telegram-এ "
                        + "member হয়ে নাও — membership/invite ছাড়া private "
                        + "channel-এ ঢোকা যায় না।",
                        "Channel not found. For a private channel use an "
                        + "invite link (t.me/+...) or join it in Telegram "
                        + "first — private channels cannot be accessed "
                        + "without membership/invite."));
            }
        });
    }
    private void linkChannel(long chatId, String title) {
        Set<String> linked = new HashSet<>(store.prefs()
                .getStringSet("linked_ids", new HashSet<>()));
        linked.add(String.valueOf(chatId));
        store.prefs().edit().putStringSet("linked_ids", linked).apply();
        toast(L("🔗 Channel যোগ হয়েছে: ","🔗 Channel added: ") + title);
        loadFolders();
        showFolderTab();
    }

    /** Pagination: load the next 100 older messages in the open folder. */
    private void loadOlderFiles() {
        if (currentFolder == null || oldestMessageId == 0) {
            toast(L("আর পুরনো file নেই","No older files"));
            return;
        }
        setStatus(L("পুরনো file লোড হচ্ছে…","Loading older files…"));
        send(new TdApi.GetChatHistory(currentFolder.chatId,
                oldestMessageId, 0, 100, false), r -> {
            if (r instanceof TdApi.Messages) {
                TdApi.Message[] msgs = ((TdApi.Messages) r).messages;
                if (msgs.length == 0) {
                    toast(L("আর পুরনো file নেই","No older files"));
                    setStatus(items.size() + " files");
                    return;
                }
                int added = 0;
                for (TdApi.Message m : msgs) {
                    oldestMessageId = m.id;
                    Item it = parseItem(m, currentFolder);
                    if (it == null) continue;
                    boolean dup = false;
                    for (Item ex : items)
                        if (ex.messageId == it.messageId) { dup = true; break; }
                    if (!dup) { items.add(it); added++; }
                }
                setStatus(items.size() + L(" files • আরও "," files • +")
                        + added + L(" পুরনো file"," older files"));
                renderItems("");
            } else if (r instanceof TdApi.Error) {
                setStatus("Error: " + ((TdApi.Error) r).message);
            }
        });
    }

    // ---------- Copy (forward without deleting the original) ----------
    private void copyItem(Item it, Folder target) {
        moveOrCopy(java.util.Collections.singletonList(it), target, false);
    }
    private void copySelected() {
        moveOrCopy(selectedItems(), null, false);
    }
}
