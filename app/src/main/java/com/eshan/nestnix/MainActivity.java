package com.eshan.nestnix;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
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
        int thumbFileId; byte[] miniThumb; String mime; int duration;
    }
    private final List<Folder> folders = new ArrayList<>();
    private Folder currentFolder;
    private final List<Item> items = new ArrayList<>();      // current view
    private final List<Item> allItems = new ArrayList<>();   // across folders (loaded)
    private boolean statsLoaded = false;
    private final Set<Integer> downloading = new HashSet<>(); // export-to-Downloads
    private final java.util.Map<Integer, Item> offlineDownloading = new java.util.HashMap<>();
    private final java.util.Map<Integer, ImageView> thumbWaiters = new java.util.HashMap<>();
    private final java.util.Map<Integer, Bitmap> thumbCache = new java.util.HashMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SecureStore(this);
        applyTheme();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(22), dp(20), dp(28));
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
        checkRemoteSwitch();
    }

    private GradientDrawable gradient() {
        int[] colors = darkTheme
                ? new int[]{Color.parseColor("#0B1220"), Color.parseColor("#101A2C"),
                        Color.parseColor("#141126")}
                : new int[]{Color.parseColor("#EAF3FC"), Color.parseColor("#F4F7FA"),
                        Color.parseColor("#FDF6EE")};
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
        bar.setBackgroundColor(darkTheme ? Color.parseColor("#0E1626") : Color.WHITE);
        bar.setElevation(dp(10));
        bar.addView(navItem("🏠", "Home", v -> { if (ready) showHome(); }));
        bar.addView(navItem("📚", "Library", v -> { if (ready) showLibrary("media", "🖼️ Photos & videos", ""); }));
        bar.addView(navItem("⬆", "Upload", v -> { if (ready) uploadFromHome(); }));
        bar.addView(navItem("⬇", "Offline", v -> { if (ready) showOffline(); }));
        bar.addView(navItem("⚙️", "Settings", v -> { if (ready) renderSettings(); }));
    }
    private TextView navItem(String emoji, String label, View.OnClickListener l) {
        TextView t = tv(emoji + "\n" + label, 12, MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(6), 0, dp(4));
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        t.setOnClickListener(l);
        return t;
    }
    private void showNav(boolean show) {
        if (navBar != null) navBar.setVisibility(show ? View.VISIBLE : View.GONE);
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
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    /** Big heading with a colored accent tail. */
    private TextView heading(String main, String accent, int accentColor) {
        TextView t = new TextView(this);
        SpannableString ss = new SpannableString(main + accent);
        ss.setSpan(new ForegroundColorSpan(accentColor), main.length(),
                main.length() + accent.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(ss); t.setTextSize(30); t.setTextColor(INK);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.05f);
        t.setLayoutParams(lp(-1, -2, 10, 4));
        return t;
    }
    private TextView badge(String s) {
        TextView t = tv(s, 13, INK, true);
        t.setBackground(rounded(CARD_BG, 999));
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMargins(0, dp(6), 0, dp(6)); t.setLayoutParams(p);
        t.setElevation(dp(2));
        return t;
    }
    private LinearLayout card(int bg) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(bg, 24));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setLayoutParams(lp(-1, -2, 8, 8));
        c.setElevation(dp(3));
        return c;
    }
    private TextView pillBtn(String s, int bg, int fg, View.OnClickListener l) {
        TextView b = tv(s, 16, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(bg, 999));
        b.setPadding(dp(18), dp(14), dp(18), dp(14));
        b.setLayoutParams(lp(-1, -2, 8, 8));
        b.setOnClickListener(l);
        return b;
    }
    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setHintTextColor(MUTED); e.setTextColor(INK);
        e.setTextSize(16); e.setInputType(type);
        e.setBackground(rounded(CARD_BG, 999));
        e.setPadding(dp(20), dp(15), dp(20), dp(15));
        e.setLayoutParams(lp(-1, -2, 8, 8));
        e.setElevation(dp(2));
        return e;
    }
    private void setStatus(String s) {
        runOnUiThread(() -> { if (status != null) status.setText(s); });
    }
    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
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
        root.addView(heading("তোমার পুরো cloud\n", "এক নজরে", GREEN));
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

        // Dark storage card
        LinearLayout dark = card(DARK);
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
        dark.addView(tv(statsLoaded ? humanSize(totalSize()) : "—", 40, Color.WHITE, true));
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
                icon.setBackground(rounded(FOLDER_COLORS[i % FOLDER_COLORS.length], 14));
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
                row.setOnClickListener(v -> openFolder(f));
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
                rec.addView(libraryRow(it.emoji, it.name,
                        humanSize(it.size) + " • 📁 " + it.folderTitle,
                        v -> openItem(it, recent)));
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
        TextView icon = tv("📁", 30, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(rounded(FOLDER_COLORS[idx % FOLDER_COLORS.length], 16));
        icon.setPadding(dp(6), dp(10), dp(6), dp(10));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(64), -2);
        icon.setLayoutParams(ip);
        c.addView(icon);
        TextView name = tv(f.title, 16, INK, true);
        name.setMaxLines(1);
        name.setLayoutParams(lp(-1, -2, 10, 0));
        c.addView(name);
        c.addView(tv(f.count < 0 ? "লোড হচ্ছে…" : f.count + " files", 12, MUTED, false));
        c.setOnClickListener(v -> openFolder(f));
        return c;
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
        new AlertDialog.Builder(this).setTitle("নতুন Folder").setView(name)
                .setPositiveButton("Create", (d, w) -> {
                    String n = name.getText().toString().trim();
                    if (n.toLowerCase(Locale.ROOT).contains("vault")) {
                        toast("Vault-এর জন্য নিচের Private Vault row ব্যবহার করো");
                    } else createFolder(n);
                })
                .setNegativeButton("Cancel", null).show();
    }
    private void uploadFromHome() {
        List<Folder> visible = visibleFolders();
        if (visible.isEmpty()) { toast("আগে একটা folder বানাও"); return; }
        String[] names = new String[visible.size()];
        for (int i = 0; i < visible.size(); i++) names[i] = visible.get(i).title;
        new AlertDialog.Builder(this).setTitle("কোন folder-এ upload করবে?")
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
        new AlertDialog.Builder(this).setTitle("🔒 Vault PIN বসাও")
                .setMessage("এই PIN ছাড়া Vault খুলবে না। PIN ভুলে গেলে app থেকে"
                        + " ফেরত পাওয়া যাবে না — মনে রেখো।")
                .setView(box)
                .setPositiveButton("বসাও", (d, w) -> {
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
                .setNegativeButton("Cancel", null).show();
    }
    private void askVaultPin(Runnable after) {
        EditText pin = pinInput("Vault PIN");
        new AlertDialog.Builder(this).setTitle("🔒 Private Vault")
                .setMessage("Vault খুলতে PIN দাও।")
                .setView(pin)
                .setPositiveButton("খোলো", (d, w) -> {
                    if (vaultPinMatches(pin.getText().toString().trim())) after.run();
                    else toast("ভুল PIN ❌");
                })
                .setNegativeButton("Cancel", null).show();
    }
    private void changeVaultPin() {
        if (!vaultPinSet()) { setVaultPin(null); return; }
        askVaultPin(() -> setVaultPin(null));
    }
    private void openVault() {
        Runnable enter = () -> {
            Folder v = vaultFolder();
            if (v != null) { openFolder(v); return; }
            new AlertDialog.Builder(this).setTitle("🔒 Private Vault")
                    .setMessage("Vault-এর জন্য আলাদা একটা private folder বানানো হবে।")
                    .setPositiveButton("বানাও", (d, w) -> createFolder("Private Vault"))
                    .setNegativeButton("Cancel", null).show();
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
        root.addView(badge("⚙️  Settings"));
        root.addView(heading("তোমার মতো করে\n", "সাজাও", BLUE));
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
        root.addView(c);
        root.addView(autoBackupCard());
        startSettingsPoller();
        LinearLayout about = card(CARD_BG);
        about.addView(tv("🪺 Nestnix 1.6.0", 17, INK, true));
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
            final int[] pending = {ids.length};
            for (long id : ids) {
                send(new TdApi.GetChat(id), cr -> {
                    if (cr instanceof TdApi.Chat) {
                        TdApi.Chat c = (TdApi.Chat) cr;
                        if (c.type instanceof TdApi.ChatTypeSupergroup
                                && ((TdApi.ChatTypeSupergroup) c.type).isChannel) {
                            if (saved.contains(String.valueOf(c.id))) {
                                Folder f = new Folder(); f.chatId = c.id; f.title = c.title;
                                found.add(f);
                                if (--pending[0] == 0) onFoldersLoaded(found);
                                return;
                            }
                            long sgId = ((TdApi.ChatTypeSupergroup) c.type).supergroupId;
                            send(new TdApi.GetSupergroupFullInfo(sgId), fr -> {
                                if (fr instanceof TdApi.SupergroupFullInfo
                                        && ((TdApi.SupergroupFullInfo) fr).description != null
                                        && ((TdApi.SupergroupFullInfo) fr).description.contains(MARKER)) {
                                    Folder f = new Folder(); f.chatId = c.id; f.title = c.title;
                                    found.add(f);
                                }
                                if (--pending[0] == 0) onFoldersLoaded(found);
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
        root.addView(pillBtn("⬆  Upload File", DARK, Color.WHITE, v -> pickFile()));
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
            if (r instanceof TdApi.Messages) {
                for (TdApi.Message m : ((TdApi.Messages) r).messages) {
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
            if (d.thumbnail != null && d.thumbnail.file != null)
                it.thumbFileId = d.thumbnail.file.id;
            if (d.minithumbnail != null) it.miniThumb = d.minithumbnail.data;
        } else if (c instanceof TdApi.MessagePhoto) {
            TdApi.Photo photo = ((TdApi.MessagePhoto) c).photo;
            TdApi.PhotoSize[] sizes = photo.sizes;
            if (sizes.length == 0) return null;
            TdApi.PhotoSize best = sizes[sizes.length - 1];
            it.fileId = best.photo.id; it.size = best.photo.size;
            it.name = "photo_" + m.id + ".jpg"; it.kind = "photo"; it.emoji = "🖼️";
            it.mime = "image/jpeg";
            for (TdApi.PhotoSize ps : sizes)
                if (ps.width <= 320) it.thumbFileId = ps.photo.id;
            if (photo.minithumbnail != null) it.miniThumb = photo.minithumbnail.data;
        } else if (c instanceof TdApi.MessageVideo) {
            TdApi.Video v = ((TdApi.MessageVideo) c).video;
            it.fileId = v.video.id; it.size = v.video.size;
            it.name = (v.fileName == null || v.fileName.isEmpty())
                    ? "video_" + m.id + ".mp4" : v.fileName;
            it.kind = "video"; it.emoji = "🎬"; it.mime = v.mimeType;
            it.duration = v.duration;
            if (v.thumbnail != null && v.thumbnail.file != null)
                it.thumbFileId = v.thumbnail.file.id;
            if (v.minithumbnail != null) it.miniThumb = v.minithumbnail.data;
        } else if (c instanceof TdApi.MessageAudio) {
            TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
            it.fileId = a.audio.id; it.size = a.audio.size;
            it.name = a.fileName; it.kind = "audio"; it.emoji = "🎵";
            it.mime = a.mimeType; it.duration = a.duration;
            if (a.albumCoverThumbnail != null && a.albumCoverThumbnail.file != null)
                it.thumbFileId = a.albumCoverThumbnail.file.id;
            if (a.albumCoverMinithumbnail != null)
                it.miniThumb = a.albumCoverMinithumbnail.data;
        } else return null;
        if (it.name == null || it.name.isEmpty()) it.name = "file_" + m.id;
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
            for (Item it : items) {
                if (!q.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(q)) continue;
                shown++;
                LinearLayout row = card(CARD_BG);
                row.setTag("item");
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.addView(thumbView(it));
                LinearLayout t = new LinearLayout(this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setPadding(dp(14), 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                TextView name = tv((starred.contains(String.valueOf(it.messageId)) ? "⭐ " : "")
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
                if (gridView()) {
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setGravity(Gravity.START);
                    LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(0, -2, 1);
                    gp.setMargins(shown % 2 == 1 ? 0 : dp(6), dp(6),
                            shown % 2 == 1 ? dp(6) : 0, dp(6));
                    row.setLayoutParams(gp);
                    if (shown % 2 == 1) {
                        gridRow = new LinearLayout(this);
                        gridRow.setOrientation(LinearLayout.HORIZONTAL);
                        gridRow.setTag("item");
                        root.addView(gridRow);
                    }
                    if (gridRow != null) gridRow.addView(row);
                } else {
                    root.addView(row);
                }
            }
            if (gridView() && shown % 2 == 1 && gridRow != null) {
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
        if (req != PICK_FILE || res != RESULT_OK || data == null || data.getData() == null) return;
        if (currentFolder == null) return;
        Uri uri = data.getData();
        setStatus("Upload প্রস্তুত হচ্ছে…");
        new Thread(() -> {
            try {
                String name = queryName(uri);
                File tmp = new File(getCacheDir(), "up_" + System.currentTimeMillis() + "_" + name);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                TdApi.InputMessageContent content = new TdApi.InputMessageDocument(
                        new TdApi.InputDocument(new TdApi.InputFileLocal(tmp.getAbsolutePath()), null, true),
                        new TdApi.FormattedText(name, new TdApi.TextEntity[0]));
                send(new TdApi.SendMessage(currentFolder.chatId, null, null, null, null, content), r -> {
                    if (r instanceof TdApi.Error) setStatus("Upload error: " + ((TdApi.Error) r).message);
                    else {
                        toast("Upload শুরু হয়েছে ⬆️");
                        setStatus("Upload হচ্ছে… কিছুক্ষণ পর Refresh করো।");
                        if ("home".equals(screen)) loadFolders();
                    }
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
        if ("photo".equals(it.kind)) {
            for (Item p : context) {
                if (!"photo".equals(p.kind)) continue;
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
        return new MediaActivity.Entry(it.fileId, it.name, it.kind, it.size,
                local, it.miniThumb);
    }
    private void itemMenu(Item it) {
        String key = OfflineStore.key(it.chatId, it.messageId);
        boolean isOffline = OfflineStore.get(this, key) != null;
        boolean starred = store.prefs().getStringSet("starred", new HashSet<>())
                .contains(String.valueOf(it.messageId));
        String[] options = {
                ("video".equals(it.kind) || "audio".equals(it.kind))
                        ? "▶  Play (streaming)" : "👁  Preview",
                isOffline ? "🗑  Remove offline copy"
                        : "⬇  Make offline (শুধু app-এর ভেতরে)",
                "💾  Save to phone (Downloads — gallery-তে দেখা যাবে)",
                starred ? "⭐  Star সরাও" : "⭐  Star দাও"};
        new AlertDialog.Builder(this).setTitle(it.name)
                .setItems(options, (d, w) -> {
                    if (w == 0) openItem(it, items);
                    else if (w == 1) {
                        if (isOffline) {
                            OfflineStore.remove(this, key);
                            toast("Offline copy মুছে গেছে");
                            renderItems("");
                        } else makeOffline(it);
                    }
                    else if (w == 2) exportToDownloads(it);
                    else toggleStar(it);
                }).show();
    }
    /** Download into app-private storage only — never gallery/Downloads. */
    private void makeOffline(Item it) {
        if (offlineDownloading.containsKey(it.fileId)) {
            toast("Offline download চলছেই…");
            return;
        }
        offlineDownloading.put(it.fileId, it);
        setStatus("⬇ Offline হচ্ছে: " + it.name);
        send(new TdApi.DownloadFile(it.fileId, 16, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    finishOffline(it, f.local.path);
            } else if (r instanceof TdApi.Error) {
                offlineDownloading.remove(it.fileId);
                setStatus("Offline error: " + ((TdApi.Error) r).message);
            }
        });
    }
    private void finishOffline(Item it, String tdPath) {
        offlineDownloading.remove(it.fileId);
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
            String emoji = "photo".equals(e.kind) ? "🖼️" : "video".equals(e.kind)
                    ? "🎬" : "audio".equals(e.kind) ? "🎵" : "📄";
            TextView chip = tv(emoji, 20, INK, false);
            chip.setBackground(rounded(CHIP_BG, 16));
            chip.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.addView(chip);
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
                    new AlertDialog.Builder(this).setTitle("সব offline মুছবে?")
                            .setMessage("শুধু ফোনের offline copy মুছবে, cloud-এর file থাকবে।")
                            .setPositiveButton("মুছো", (d, w) -> {
                                OfflineStore.clearAll(this);
                                showOffline();
                            })
                            .setNegativeButton("Cancel", null).show()));
        root.addView(pillBtn("⬅  Back to Home", CARD_BG, INK, v -> showHome()));
    }
    /** Row thumbnail: minithumbnail instantly, real thumbnail downloaded
     *  into TDLib's private dir and cached in memory. */
    private View thumbView(Item it) {
        FrameLayout box = new FrameLayout(this);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(56), dp(56));
        box.setLayoutParams(bp);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(rounded(CHIP_BG, 14));
        iv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        box.addView(iv);
        TextView play = tv("video".equals(it.kind) ? "▶" : it.emoji,
                "video".equals(it.kind) ? 16 : 20, Color.WHITE, true);
        play.setGravity(Gravity.CENTER);
        play.setShadowLayer(6, 0, 1, Color.BLACK);
        play.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        box.addView(play);
        Bitmap cached = thumbCache.get(it.thumbFileId);
        if (cached != null) iv.setImageBitmap(cached);
        else if (it.miniThumb != null) {
            Bitmap mini = BitmapFactory.decodeByteArray(
                    it.miniThumb, 0, it.miniThumb.length);
            if (mini != null) iv.setImageBitmap(mini);
            if (it.thumbFileId != 0) loadThumb(it, iv);
        } else if (it.thumbFileId != 0) loadThumb(it, iv);
        return box;
    }
    private void loadThumb(Item it, ImageView iv) {
        thumbWaiters.put(it.thumbFileId, iv);
        TdClient.send(new TdApi.DownloadFile(it.thumbFileId, 1, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                if (f.local != null && f.local.isDownloadingCompleted)
                    runOnUiThread(() -> applyThumb(f));
            }
        });
    }
    private void applyThumb(TdApi.File f) {
        if (f.local == null || f.local.path == null) return;
        Bitmap bmp = BitmapFactory.decodeFile(f.local.path);
        if (bmp == null) return;
        if (thumbCache.size() > 120) thumbCache.clear();
        thumbCache.put(f.id, bmp);
        ImageView iv = thumbWaiters.remove(f.id);
        if (iv != null) iv.setImageBitmap(bmp);
    }

    /** Explicit user export to Downloads/Nestnix (visible outside app). */
    private void exportToDownloads(Item it) {
        setStatus("Download হচ্ছে: " + it.name);
        downloading.add(it.fileId);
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
                setStatus("⬇ Offline হচ্ছে: " + off.name + " • "
                        + (f.local.downloadedPrefixSize * 100 / off.size) + "%");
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
}
