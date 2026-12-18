package com.eshan.nestnix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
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
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Nestnix — Telegram cloud storage.
 * Each "folder" is a private Telegram channel created by this app
 * (description marker below). API credentials are injected at build time from GitHub Actions
 * secrets (BuildConfig); login is phone number + code only.
 */
public class MainActivity extends Activity {
    private static final String MARKER = "Nestnix folder";
    private static final int PICK_FILE = 42;
    private static final int BG = Color.parseColor("#0B1D26");
    private static final int CARD = Color.parseColor("#12303F");
    private static final int ACCENT = Color.parseColor("#2DD4BF");
    private static final int TEXT = Color.WHITE;
    private static final int MUTED = Color.parseColor("#9FB6C1");

    private SecureStore store;
    private Client client;
    private LinearLayout root;
    private TextView status;
    private boolean ready = false;
    private String pendingPhone = "";

    static class Folder { long chatId; String title; }
    static class Item {
        long messageId; int fileId; String name; long size; int date; String kind;
    }
    private final List<Folder> folders = new ArrayList<>();
    private Folder currentFolder;
    private final List<Item> items = new ArrayList<>();
    private final Set<Integer> downloading = new HashSet<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new SecureStore(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(18), dp(18), dp(18), dp(18));
        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
        checkRemoteSwitch();
    }

    /** Remote switch: owner can disable installed copies by setting
     *  "enabled": false in switch.json in the GitHub repo.
     *  Network failure fails open (app still works offline-first);
     *  a previously seen disabled state stays disabled. */
    private void checkRemoteSwitch() {
        header("Nestnix", "Checking…");
        new Thread(() -> {
            // Cached state is the fallback when fetch fails (offline).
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
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"message\":\"([^\"]*)\"").matcher(sb.toString());
                if (m.find()) msg = m.group(1);
            } catch (Exception ignored) { /* fail open */ }
            final boolean en = enabled; final String fm = msg;
            runOnUiThread(() -> {
                store.prefs().edit().putBoolean("remote_disabled", !en)
                        .putString("remote_message", fm).apply();
                if (!en) {
                    showDisabled(fm);
                } else if (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isEmpty()) {
                    showSetupIncomplete();
                } else {
                    showConnecting();
                    startClient();
                }
            });
        }).start();
    }

    private void showDisabled(String msg) {
        header("অ্যাপটি বন্ধ করা হয়েছে", msg == null || msg.isEmpty()
                ? "এই app-টা owner বন্ধ করে দিয়েছে। / This app has been disabled by its owner."
                : msg);
        root.addView(btn("🔄 আবার চেক করো / Re-check", v -> checkRemoteSwitch()));
    }

    // ---------- UI helpers ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }
    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setHintTextColor(MUTED); e.setTextColor(TEXT);
        e.setInputType(type); e.setBackgroundColor(CARD);
        e.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6)); e.setLayoutParams(lp);
        return e;
    }
    private Button btn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setTextColor(Color.parseColor("#06222B"));
        b.setBackgroundColor(ACCENT); b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6)); b.setLayoutParams(lp);
        return b;
    }
    private Button ghostBtn(String s, View.OnClickListener l) {
        Button b = btn(s, l);
        b.setBackgroundColor(CARD); b.setTextColor(TEXT);
        return b;
    }
    private void header(String title, String sub) {
        root.removeAllViews();
        root.addView(tv("🪺 Nestnix", 26, ACCENT, true));
        root.addView(tv(title, 19, TEXT, true));
        if (sub != null) root.addView(tv(sub, 13, MUTED, false));
        status = tv("", 13, ACCENT, false);
        root.addView(status);
    }
    private void setStatus(String s) { runOnUiThread(() -> { if (status != null) status.setText(s); }); }
    private void toast(String s) { runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

    // ---------- Screens ----------
    private void showSetupIncomplete() {
        loginHeader("সেটআপ বাকি আছে",
                "অ্যাপের সেটআপ এখনো শেষ হয়নি। Owner-কে জানাও — "
                + "GitHub repo-র secret-এ TELEGRAM_API_ID ও TELEGRAM_API_HASH বসাতে হবে।");
    }

    private void loginHeader(String title, String sub) {
        root.removeAllViews();
        TextView logo = tv("🪺", 64, ACCENT, true);
        logo.setGravity(Gravity.CENTER);
        root.addView(logo);
        TextView name = tv("Nestnix", 40, TEXT, true);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        TextView tag = tv("তোমার নিজের Telegram ক্লাউড", 15, MUTED, false);
        tag.setGravity(Gravity.CENTER);
        root.addView(tag);
        TextView t = tv(title, 22, TEXT, true);
        t.setPadding(0, dp(28), 0, dp(4));
        root.addView(t);
        if (sub != null) root.addView(tv(sub, 14, MUTED, false));
        status = tv("", 14, ACCENT, false);
        root.addView(status);
    }

    private EditText bigInput(String hint, int type) {
        EditText e = input(hint, type);
        e.setTextSize(20);
        e.setPadding(dp(16), dp(18), dp(16), dp(18));
        return e;
    }

    private Button bigBtn(String s, View.OnClickListener l) {
        Button b = btn(s, l);
        b.setTextSize(19);
        b.setPadding(dp(16), dp(16), dp(16), dp(16));
        return b;
    }

    private void showConnecting() {
        header("Connecting…", "Telegram-এ connect হচ্ছে…");
    }

    private void showPhone() {
        loginHeader("লগইন করো", "তোমার Telegram ফোন নম্বরটা দাও, কোড পাঠানো হবে।");
        EditText phone = bigInput("01XXXXXXXXX", InputType.TYPE_CLASS_PHONE);
        String p = !pendingPhone.isEmpty() ? pendingPhone : store.prefs().getString("phone", "");
        phone.setText(p.isEmpty() ? "+880" : p);
        phone.setSelection(phone.getText().length());
        root.addView(phone);
        root.addView(bigBtn("লগইন  →", v -> {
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
        loginHeader("কোডটা দাও", "Telegram অ্যাপে আসা login code-টা এখানে বসাও।");
        EditText code = bigInput("• • • • •", InputType.TYPE_CLASS_NUMBER);
        code.setGravity(Gravity.CENTER);
        code.setTextSize(28);
        root.addView(code);
        root.addView(bigBtn("যাচাই করো  ✓", v -> {
            setStatus("যাচাই হচ্ছে…");
            send(new TdApi.CheckAuthenticationCode(code.getText().toString().trim()), r -> {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
            });
        }));
    }

    private void showPassword() {
        loginHeader("পাসওয়ার্ড দাও", "তোমার Telegram two-step verification password-টা দাও।");
        EditText pw = bigInput("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(pw);
        root.addView(bigBtn("Unlock  →", v ->
            send(new TdApi.CheckAuthenticationPassword(pw.getText().toString()), r -> {
                if (r instanceof TdApi.Error) setStatus("Error: " + ((TdApi.Error) r).message);
            })));
    }

    private void resetSetup() {
        if (client != null) { try { client.send(new TdApi.LogOut(), r -> {}); } catch (Exception ignored) {} }
        client = null; ready = false; pendingPhone = "";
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
        try { System.loadLibrary("tdjni"); } catch (Throwable t) { setStatus("TDLib load failed: " + t.getMessage()); return; }
        client = Client.create(obj -> {
            if (obj instanceof TdApi.UpdateAuthorizationState) {
                onAuth(((TdApi.UpdateAuthorizationState) obj).authorizationState);
            } else if (obj instanceof TdApi.UpdateFile) {
                onFileUpdate(((TdApi.UpdateFile) obj).file);
            }
        }, e -> {}, e -> {});
        // Kick TDLib so it emits the first authorization state.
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
                        Build.MODEL, Build.VERSION.RELEASE, "1.1.0"), r -> {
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
                showHome();
            } else if (s instanceof TdApi.AuthorizationStateClosed) {
                client = null; ready = false;
            } else {
                showConnecting();
                setStatus("State: " + s.getClass().getSimpleName());
            }
        });
    }

    // ---------- Home / folders ----------
    private void showHome() {
        currentFolder = null;
        header("আমার Folder / My Folders", "প্রতিটা folder = তোমার নিজের private Telegram channel।");
        root.addView(btn("➕ New Folder / নতুন folder", v -> {
            EditText name = input("Folder name", InputType.TYPE_CLASS_TEXT);
            new AlertDialog.Builder(this).setTitle("New Folder").setView(name)
                    .setPositiveButton("Create", (d, w) -> createFolder(name.getText().toString().trim()))
                    .setNegativeButton("Cancel", null).show();
        }));
        root.addView(ghostBtn("🔄 Refresh", v -> loadFolders()));
        root.addView(ghostBtn("Logout / লগআউট", v -> resetSetup()));
        loadFolders();
    }

    private void createFolder(String name) {
        if (name.isEmpty()) { toast("Folder-এর নাম দাও"); return; }
        setStatus("Folder তৈরি হচ্ছে…");
        send(new TdApi.CreateNewSupergroupChat(name, false, true,
                MARKER + " — private cloud storage (Nestnix)", null, 0, false), r -> {
            if (r instanceof TdApi.Chat) {
                TdApi.Chat c = (TdApi.Chat) r;
                Set<String> saved = new HashSet<>(store.prefs().getStringSet("folder_ids", new HashSet<>()));
                saved.add(String.valueOf(c.id));
                store.prefs().edit().putStringSet("folder_ids", saved).apply();
                toast("Folder তৈরি হয়েছে ✅");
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
            if (ids.length == 0) { renderFolders(found); return; }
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
                                if (--pending[0] == 0) renderFolders(found);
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
                                if (--pending[0] == 0) renderFolders(found);
                            });
                            return;
                        }
                    }
                    if (--pending[0] == 0) renderFolders(found);
                });
            }
        });
    }

    private void renderFolders(List<Folder> found) {
        folders.clear(); folders.addAll(found);
        runOnUiThread(() -> {
            // Rebuild keeping header/buttons: easiest is full home redraw minus reload.
            header("আমার Folder / My Folders",
                    "📊 Dashboard: " + folders.size() + " folder(s) • প্রতিটা folder = private Telegram channel");
            root.addView(btn("➕ New Folder / নতুন folder", v -> {
                EditText name = input("Folder name", InputType.TYPE_CLASS_TEXT);
                new AlertDialog.Builder(this).setTitle("New Folder").setView(name)
                        .setPositiveButton("Create", (d, w) -> createFolder(name.getText().toString().trim()))
                        .setNegativeButton("Cancel", null).show();
            }));
            if (folders.isEmpty())
                root.addView(tv("এখনো কোনো folder নেই। উপরে New Folder চাপ দাও।", 14, MUTED, false));
            for (Folder f : folders) {
                root.addView(ghostBtn("📁  " + f.title, v -> openFolder(f)));
            }
            root.addView(ghostBtn("🔄 Refresh", v -> loadFolders()));
            root.addView(ghostBtn("Logout / লগআউট", v -> resetSetup()));
        });
    }

    // ---------- Folder / files ----------
    private void openFolder(Folder f) {
        currentFolder = f;
        header("📁 " + f.title, "File-এ চাপ দিলে Downloads-এ download হবে।");
        EditText search = input("🔍 Search files…", InputType.TYPE_CLASS_TEXT);
        root.addView(search);
        root.addView(btn("⬆️ Upload File", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("*/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, PICK_FILE);
        }));
        root.addView(ghostBtn("⬅️ Back to Folders", v -> showHome()));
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
                    Item it = parseItem(m);
                    if (it != null) items.add(it);
                }
                long total = 0; for (Item it : items) total += it.size;
                setStatus(items.size() + " file(s) • মোট " + humanSize(total));
            } else if (r instanceof TdApi.Error) {
                setStatus("Error: " + ((TdApi.Error) r).message);
            }
            renderItems("");
        });
    }

    private Item parseItem(TdApi.Message m) {
        Item it = new Item();
        it.messageId = m.id; it.date = m.date;
        TdApi.MessageContent c = m.content;
        if (c instanceof TdApi.MessageDocument) {
            TdApi.Document d = ((TdApi.MessageDocument) c).document;
            it.fileId = d.document.id; it.size = d.document.size;
            it.name = d.fileName; it.kind = "📄";
        } else if (c instanceof TdApi.MessagePhoto) {
            TdApi.PhotoSize[] sizes = ((TdApi.MessagePhoto) c).photo.sizes;
            if (sizes.length == 0) return null;
            TdApi.PhotoSize best = sizes[sizes.length - 1];
            it.fileId = best.photo.id; it.size = best.photo.size;
            it.name = "photo_" + m.id + ".jpg"; it.kind = "🖼️";
        } else if (c instanceof TdApi.MessageVideo) {
            TdApi.Video v = ((TdApi.MessageVideo) c).video;
            it.fileId = v.video.id; it.size = v.video.size;
            it.name = (v.fileName == null || v.fileName.isEmpty()) ? "video_" + m.id + ".mp4" : v.fileName;
            it.kind = "🎬";
        } else if (c instanceof TdApi.MessageAudio) {
            TdApi.Audio a = ((TdApi.MessageAudio) c).audio;
            it.fileId = a.audio.id; it.size = a.audio.size;
            it.name = a.fileName; it.kind = "🎵";
        } else {
            return null;
        }
        if (it.name == null || it.name.isEmpty()) it.name = "file_" + m.id;
        return it;
    }

    private void renderItems(String query) {
        runOnUiThread(() -> {
            // Remove old item rows (tagged) then add fresh ones.
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                if ("item".equals(root.getChildAt(i).getTag())) root.removeViewAt(i);
            }
            String q = query.toLowerCase(Locale.ROOT);
            SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy", Locale.getDefault());
            for (Item it : items) {
                if (!q.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(q)) continue;
                Button b = ghostBtn(it.kind + "  " + it.name + "\n" + humanSize(it.size)
                        + " • " + fmt.format(new Date(it.date * 1000L)) + " • ⬇️ Download",
                        v -> download(it));
                b.setTag("item");
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                root.addView(b);
            }
        });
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
                    else { toast("Upload শুরু হয়েছে ⬆️"); setStatus("Upload হচ্ছে… কিছুক্ষণ পর Refresh করো।"); }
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
                if (f.local != null && f.local.isDownloadingCompleted) saveToDownloads(it, f.local.path);
            } else if (r instanceof TdApi.Error) {
                setStatus("Download error: " + ((TdApi.Error) r).message);
            }
        });
    }

    private void onFileUpdate(TdApi.File f) {
        if (f.local != null && f.local.isDownloadingCompleted && downloading.contains(f.id)) {
            downloading.remove(f.id);
            for (Item it : items) {
                if (it.fileId == f.id) { saveToDownloads(it, f.local.path); return; }
            }
        }
    }

    private void saveToDownloads(Item it, String path) {
        new Thread(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, it.name);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Nestnix");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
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
