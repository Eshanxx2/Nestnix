package com.eshan.nestnix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.drinkless.tdlib.Client;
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

    // Premium light palette
    private static final int INK = Color.parseColor("#101828");
    private static final int MUTED = Color.parseColor("#667085");
    private static final int BLUE = Color.parseColor("#1593E6");
    private static final int GREEN = Color.parseColor("#0E9F6E");
    private static final int ORANGE = Color.parseColor("#F97316");
    private static final int PURPLE = Color.parseColor("#7C5CFC");
    private static final int DARK = Color.parseColor("#101828");
    private static final int CARD_BG = Color.WHITE;
    private static final int CHIP_BG = Color.parseColor("#EEF4FA");
    private static final int[] FOLDER_COLORS = {
            Color.parseColor("#101828"), Color.parseColor("#F45B8A"),
            Color.parseColor("#8A94A6"), Color.parseColor("#12B5A5"),
            Color.parseColor("#F59E0B"), Color.parseColor("#7C5CFC"),
            Color.parseColor("#1593E6"), Color.parseColor("#0E9F6E")};

    private SecureStore store;
    private Client client;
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
    }
    private final List<Folder> folders = new ArrayList<>();
    private Folder currentFolder;
    private final List<Item> items = new ArrayList<>();      // current view
    private final List<Item> allItems = new ArrayList<>();   // across folders (loaded)
    private boolean statsLoaded = false;
    private final Set<Integer> downloading = new HashSet<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SecureStore(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(22), dp(20), dp(28));
        ScrollView sv = new ScrollView(this);
        sv.setBackground(gradient());
        sv.addView(root);
        setContentView(sv);
        checkRemoteSwitch();
    }

    private GradientDrawable gradient() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#EAF3FC"), Color.parseColor("#F4F7FA"),
                        Color.parseColor("#FDF6EE")});
        return g;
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
        t.setBackground(rounded(Color.WHITE, 999));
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
        e.setBackground(rounded(Color.WHITE, 999));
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
        if (client != null) { try { client.send(new TdApi.LogOut(), r -> {}); } catch (Exception ignored) {} }
        client = null; ready = false; pendingPhone = ""; myName = "";
        folders.clear(); allItems.clear(); statsLoaded = false;
        showPhone();
    }

    // ---------- TDLib ----------
    private interface Cb { void on(TdApi.Object r); }
    private void send(TdApi.Function<?> f, Cb cb) {
        if (client == null) { toast("Not connected yet"); return; }
        client.send(f, r -> runOnUiThread(() -> cb.on(r)),
                e -> runOnUiThread(() -> setStatus("Error: " + e.getMessage())));
    }
    private void startClient() {
        if (client != null) return;
        try { System.loadLibrary("tdjni"); }
        catch (Throwable t) { setStatus("TDLib load failed: " + t.getMessage()); return; }
        client = Client.create(obj -> {
            if (obj instanceof TdApi.UpdateAuthorizationState)
                onAuth(((TdApi.UpdateAuthorizationState) obj).authorizationState);
            else if (obj instanceof TdApi.UpdateFile)
                onFileUpdate(((TdApi.UpdateFile) obj).file);
        }, e -> {}, e -> {});
        send(new TdApi.GetAuthorizationState(), r -> {
            if (r instanceof TdApi.AuthorizationState) onAuth((TdApi.AuthorizationState) r);
        });
    }
    private void onAuth(TdApi.AuthorizationState s) {
        runOnUiThread(() -> {
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                if (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isEmpty()) {
                    showSetupIncomplete(); return;
                }
                String dbKey = store.get("db_key");
                if (dbKey == null) {
                    dbKey = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID();
                    store.put("db_key", dbKey);
                }
                File dir = new File(getFilesDir(), "tdlib");
                dir.mkdirs();
                send(new TdApi.SetTdlibParameters(false,
                        dir.getAbsolutePath(), dir.getAbsolutePath(),
                        dbKey.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        true, true, true, false,
                        BuildConfig.TELEGRAM_API_ID, BuildConfig.TELEGRAM_API_HASH,
                        Locale.getDefault().toLanguageTag(),
                        Build.MODEL, Build.VERSION.RELEASE, "1.3.0"), r -> {
                    if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
                });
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
                ready = true;
                send(new TdApi.GetMe(), r -> {
                    if (r instanceof TdApi.User) {
                        TdApi.User u = (TdApi.User) r;
                        myName = u.firstName == null ? "" : u.firstName;
                        if ("home".equals(screen)) renderHome();
                    }
                });
                showHome();
            } else if (s instanceof TdApi.AuthorizationStateClosed) {
                client = null; ready = false;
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
        root.removeAllViews();
        root.addView(badge("🏠  Home"));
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
        fh.addView(tv(String.valueOf(visible.size()), 16, MUTED, true));
        root.addView(fh);
        if (visible.isEmpty()) {
            LinearLayout empty = card(CARD_BG);
            empty.addView(tv("এখনো কোনো folder নেই।", 15, INK, true));
            empty.addView(tv("উপরে Folder বাটনে চাপ দিয়ে প্রথম folder বানাও — "
                    + "প্রতিটা folder তোমার নিজের private Telegram channel।", 13, MUTED, false));
            root.addView(empty);
        }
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

        root.addView(pillBtn("🔄 Refresh", Color.WHITE, INK, v -> loadFolders()));
        root.addView(pillBtn("Logout / লগআউট", CHIP_BG, MUTED, v -> resetSetup()));
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(Color.parseColor("#EAEEF3"));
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
        return f.title.toLowerCase(Locale.ROOT).contains("vault");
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
        currentFolder = f;
        root.removeAllViews();
        root.addView(badge("📁  Folder"));
        root.addView(heading(f.title + "\n", "এর file গুলো", ORANGE));
        root.addView(statusView());
        EditText search = input("🔍  Search files…", InputType.TYPE_CLASS_TEXT);
        root.addView(search);
        root.addView(pillBtn("⬆  Upload File", DARK, Color.WHITE, v -> pickFile()));
        root.addView(pillBtn("⬅  Back to Home", Color.WHITE, INK, v -> showHome()));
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
                        + " • file-এ চাপ দিলে download, long-press = ⭐");
            } else if (r instanceof TdApi.Error) {
                setStatus("Error: " + ((TdApi.Error) r).message);
            }
            renderItems("");
        });
    }
    private void showLibrary(String filter, String title, String query) {
        screen = "library";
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
        root.addView(pillBtn("⬅  Back to Home", Color.WHITE, INK, v -> showHome()));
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
            it.name = d.fileName; it.kind = "doc"; it.emoji = "📄";
        } else if (c instanceof TdApi.MessagePhoto) {
            TdApi.PhotoSize[] sizes = ((TdApi.MessagePhoto) c).photo.sizes;
            if (sizes.length == 0) return null;
            TdApi.PhotoSize best = sizes[sizes.length - 1];
            it.fileId = best.photo.id; it.size = best.photo.size;
            it.name = "photo_" + m.id + ".jpg"; it.kind = "photo"; it.emoji = "🖼️";
        } else if (c instanceof TdApi.MessageVideo) {
            TdApi.Video v = ((TdApi.MessageVideo) c).video;
            it.fileId = v.video.id; it.size = v.video.size;
            it.name = (v.fileName == null || v.fileName.isEmpty())
                    ? "video_" + m.id + ".mp4" : v.fileName;
            it.kind = "video"; it.emoji = "🎬";
        } else if (c instanceof TdApi.MessageAudio) {
            TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
            it.fileId = a.audio.id; it.size = a.audio.size;
            it.name = a.fileName; it.kind = "audio"; it.emoji = "🎵";
        } else return null;
        if (it.name == null || it.name.isEmpty()) it.name = "file_" + m.id;
        return it;
    }
    private void renderItems(String query) {
        runOnUiThread(() -> {
            for (int i = root.getChildCount() - 1; i >= 0; i--)
                if ("item".equals(root.getChildAt(i).getTag())) root.removeViewAt(i);
            String q = query.toLowerCase(Locale.ROOT);
            SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy", Locale.getDefault());
            Set<String> starred = store.prefs().getStringSet("starred", new HashSet<>());
            int shown = 0;
            for (Item it : items) {
                if (!q.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(q)) continue;
                shown++;
                LinearLayout row = card(CARD_BG);
                row.setTag("item");
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView chip = tv(it.emoji, 20, INK, false);
                chip.setBackground(rounded(CHIP_BG, 16));
                chip.setPadding(dp(12), dp(10), dp(12), dp(10));
                row.addView(chip);
                LinearLayout t = new LinearLayout(this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setPadding(dp(14), 0, 0, 0);
                t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                TextView name = tv((starred.contains(String.valueOf(it.messageId)) ? "⭐ " : "")
                        + it.name, 15, INK, true);
                name.setMaxLines(2);
                t.addView(name);
                t.addView(tv(humanSize(it.size) + " • "
                        + fmt.format(new Date(it.date * 1000L))
                        + ("library".equals(screen) ? " • 📁 " + it.folderTitle : ""),
                        12, MUTED, false));
                row.addView(t);
                row.addView(tv("⬇", 20, BLUE, true));
                row.setOnClickListener(v -> download(it));
                row.setOnLongClickListener(v -> { toggleStar(it); return true; });
                root.addView(row);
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
    private void download(Item it) {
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
