package com.eshan.nestnix;

import android.Manifest;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Auto Backup engine: scans Camera / Screenshots / WhatsApp media (MediaStore)
 * plus user-chosen SAF folders, and uploads new files at original quality as
 * documents into dedicated private Telegram channels, one per source:
 *   "Nestnix Backup — Camera", "Nestnix Backup — Screenshots",
 *   "Nestnix Backup — WhatsApp", "Nestnix Backup — <folder name>".
 *
 * Dedupe: a persisted set in the "autobackup" SharedPreferences. A file is
 * marked done ONLY after TDLib reports UpdateMessageSendSucceeded for its
 * message (SendMessage alone just queues the upload). Phone files are never
 * deleted or modified.
 */
public final class AutoBackup {
    public static final String PREFS = "autobackup";
    public static final String SRC_CAMERA = "camera";
    public static final String SRC_SCREENSHOTS = "screenshots";
    public static final String SRC_WHATSAPP = "whatsapp";
    /** Same marker MainActivity folder discovery looks for. */
    static final String MARKER = "Nestnix folder";

    private static final int JOB_PERIODIC = 7101;
    private static final int JOB_ONE_OFF = 7102;
    private static final int MAX_ATTEMPTS = 3;

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile boolean cancelRequested = false;
    private static volatile boolean onOpenTriggered = false;
    private static volatile String liveStatus = "";

    private AutoBackup() {}

    // ---------- Settings / persisted state ----------
    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    public static boolean enabled(Context ctx, String source) {
        return prefs(ctx).getBoolean(source, false);
    }
    public static void setEnabled(Context ctx, String source, boolean on) {
        prefs(ctx).edit().putBoolean(source, on).apply();
    }
    public static boolean wifiOnly(Context ctx) {
        return prefs(ctx).getBoolean("wifi_only", true);
    }
    public static void setWifiOnly(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("wifi_only", on).apply();
    }
    public static Set<String> safFolders(Context ctx) {
        return new HashSet<>(prefs(ctx).getStringSet("saf_folders", new HashSet<>()));
    }
    public static void addSafFolder(Context ctx, String treeUri) {
        Set<String> s = safFolders(ctx); s.add(treeUri);
        prefs(ctx).edit().putStringSet("saf_folders", s).apply();
    }
    public static void removeSafFolder(Context ctx, String treeUri) {
        Set<String> s = safFolders(ctx); s.remove(treeUri);
        prefs(ctx).edit().putStringSet("saf_folders", s).apply();
    }
    public static boolean anyEnabled(Context ctx) {
        return enabled(ctx, SRC_CAMERA) || enabled(ctx, SRC_SCREENSHOTS)
                || enabled(ctx, SRC_WHATSAPP) || !safFolders(ctx).isEmpty();
    }
    public static boolean mediaSourceEnabled(Context ctx) {
        return enabled(ctx, SRC_CAMERA) || enabled(ctx, SRC_SCREENSHOTS)
                || enabled(ctx, SRC_WHATSAPP);
    }
    public static boolean isRunning() { return RUNNING.get(); }
    public static void requestCancel() { cancelRequested = true; }

    private static Set<String> doneSet(Context ctx) {
        return new HashSet<>(prefs(ctx).getStringSet("done", new HashSet<>()));
    }
    public static Set<String> doneKeys(Context ctx) { return doneSet(ctx); }
    private static synchronized void markDone(Context ctx, String key) {
        Set<String> done = doneSet(ctx);
        done.add(key);
        prefs(ctx).edit().putStringSet("done", done)
                .putLong("last_backup_ms", System.currentTimeMillis())
                .apply();
    }
    private static void setError(Context ctx, String error) {
        prefs(ctx).edit().putString("last_error", error == null ? "" : error).apply();
    }
    private static void setPending(Context ctx, int pending) {
        prefs(ctx).edit().putInt("pending_count", pending).apply();
    }

    public static String statusSummary(Context ctx) {
        SharedPreferences p = prefs(ctx);
        int backed = p.getStringSet("done", new HashSet<>()).size();
        int pending = p.getInt("pending_count", 0);
        long last = p.getLong("last_backup_ms", 0);
        String error = p.getString("last_error", "");
        StringBuilder sb = new StringBuilder();
        if (RUNNING.get() && !liveStatus.isEmpty()) sb.append(liveStatus).append('\n');
        sb.append("✅ Backed up: ").append(backed)
          .append("  •  ⏳ Pending: ").append(pending).append('\n');
        sb.append("🕒 Last backup: ").append(last == 0 ? "never"
                : new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
                        .format(new Date(last)));
        if (error != null && !error.isEmpty())
            sb.append("\n⚠️ ").append(error);
        return sb.toString();
    }

    // ---------- Permissions / network ----------
    public static String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 33)
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }
    public static boolean hasMediaPermission(Context ctx) {
        for (String perm : mediaPermissions())
            if (ctx.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED)
                return false;
        return true;
    }
    /** Wi-Fi (or ethernet) right now? Used for the Wi-Fi-only rule everywhere. */
    public static boolean onWifi(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager)
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network net = cm.getActiveNetwork();
        if (net == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    // ---------- Scheduling ----------
    /** (Re)arms the periodic job; cancels it when nothing is enabled. */
    public static void schedulePeriodic(Context ctx) {
        Context app = ctx.getApplicationContext();
        JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!anyEnabled(app)) { js.cancel(JOB_PERIODIC); js.cancel(JOB_ONE_OFF); return; }
        JobInfo job = new JobInfo.Builder(JOB_PERIODIC,
                new ComponentName(app, BackupJobService.class))
                .setPeriodic(TimeUnit.HOURS.toMillis(1), TimeUnit.MINUTES.toMillis(15))
                .setPersisted(true)
                .setRequiredNetworkType(wifiOnly(app)
                        ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(15),
                        JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
        js.schedule(job);
    }
    /** One-off run as soon as the network rule allows (e.g. Wi-Fi returns). */
    public static void scheduleOneOff(Context ctx) {
        Context app = ctx.getApplicationContext();
        JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || !anyEnabled(app)) return;
        JobInfo job = new JobInfo.Builder(JOB_ONE_OFF,
                new ComponentName(app, BackupJobService.class))
                .setMinimumLatency(0)
                .setPersisted(true)
                .setRequiredNetworkType(wifiOnly(app)
                        ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(15),
                        JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
        js.schedule(job);
    }
    /** Manual / on-open start. The caller must be in the foreground
     *  (activity) for the foreground-service start to be allowed. */
    public static void startService(Context ctx) {
        Intent i = new Intent(ctx, AutoBackupService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }
    /** Called when the app opens and Telegram auth is ready (once per process). */
    public static void maybeStartOnOpen(Context ctx) {
        schedulePeriodic(ctx);
        if (onOpenTriggered || !anyEnabled(ctx)) return;
        onOpenTriggered = true;
        if (wifiOnly(ctx) && !onWifi(ctx)) {
            setError(ctx, "Wi-Fi-এর অপেক্ষায় আছে (Wi-Fi only চালু)");
            scheduleOneOff(ctx);
            return;
        }
        try { startService(ctx); } catch (Exception ignored) { scheduleOneOff(ctx); }
    }

    // ---------- Scanning ----------
    static final class Item {
        String source;      // camera / screenshots / whatsapp / saf:<treeUri>
        String folderTitle; // backup channel title for this source
        String key;         // dedupe key
        Uri uri;
        String name;
        long size;
        long modified;      // seconds (MediaStore) or millis (SAF) — only for sort/key
    }

    private static String classify(String relativePath) {
        if (relativePath == null) return null;
        String p = relativePath.toLowerCase(Locale.ROOT).replace('\\', '/');
        if (!p.startsWith("/")) p = "/" + p;
        if (!p.endsWith("/")) p = p + "/";
        if (p.contains("/dcim/camera/")) return SRC_CAMERA;
        if (p.contains("/pictures/screenshots/") || p.contains("/dcim/screenshots/"))
            return SRC_SCREENSHOTS;
        if (p.contains("/android/media/com.whatsapp/whatsapp/media/whatsapp images/")
                || p.contains("/android/media/com.whatsapp/whatsapp/media/whatsapp video/")
                || p.contains("/whatsapp/media/whatsapp images/")
                || p.contains("/whatsapp/media/whatsapp video/"))
            return SRC_WHATSAPP;
        return null;
    }

    private static String folderTitleFor(Context ctx, String source) {
        switch (source) {
            case SRC_CAMERA: return "Nestnix Backup — Camera";
            case SRC_SCREENSHOTS: return "Nestnix Backup — Screenshots";
            case SRC_WHATSAPP: return "Nestnix Backup — WhatsApp";
            default: return "Nestnix Backup — " + safDisplayName(ctx,
                    source.substring("saf:".length()));
        }
    }

    public static String safDisplayName(Context ctx, String treeUriString) {
        try {
            Uri tree = Uri.parse(treeUriString);
            String docId = DocumentsContract.getTreeDocumentId(tree);
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, docId);
            try (Cursor c = ctx.getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
            }
            int slash = docId.lastIndexOf('/');
            return slash >= 0 ? docId.substring(slash + 1) : docId;
        } catch (Exception e) {
            return "Folder";
        }
    }

    private static List<Item> scanMediaStore(Context ctx) {
        List<Item> out = new ArrayList<>();
        Uri[] collections = {MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI};
        String[] kinds = {"images", "video"};
        boolean modern = Build.VERSION.SDK_INT >= 29;
        String pathCol = modern ? MediaStore.MediaColumns.RELATIVE_PATH
                : MediaStore.MediaColumns.DATA;
        String[] projection = {MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED, pathCol};
        for (int k = 0; k < collections.length; k++) {
            try (Cursor c = ctx.getContentResolver().query(collections[k], projection,
                    null, null, MediaStore.MediaColumns.DATE_MODIFIED + " ASC")) {
                if (c == null) continue;
                int idI = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                int nameI = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
                int sizeI = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
                int modI = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED);
                int pathI = c.getColumnIndex(pathCol);
                while (c.moveToNext()) {
                    if (cancelRequested) break;
                    String path = pathI >= 0 ? c.getString(pathI) : null;
                    if (!modern && path != null) { // DATA is a full file path
                        int slash = path.lastIndexOf('/');
                        path = slash > 0 ? path.substring(0, slash + 1) : path;
                    }
                    String source = classify(path);
                    if (source == null || !enabled(ctx, source)) continue;
                    long size = c.isNull(sizeI) ? 0 : c.getLong(sizeI);
                    if (size <= 0) continue;
                    long id = c.getLong(idI);
                    long modified = c.isNull(modI) ? 0 : c.getLong(modI);
                    Item it = new Item();
                    it.source = source;
                    it.folderTitle = folderTitleFor(ctx, source);
                    it.key = source + "|ms:" + kinds[k] + ":" + id
                            + "|" + size + "|" + modified;
                    it.uri = ContentUris.withAppendedId(collections[k], id);
                    it.name = c.isNull(nameI) ? ("file_" + id) : c.getString(nameI);
                    it.size = size;
                    it.modified = modified;
                    out.add(it);
                }
            } catch (SecurityException e) {
                setError(ctx, "Media permission নেই — Settings থেকে Auto Backup আবার চালু করো");
            } catch (Exception e) {
                setError(ctx, "Scan error: " + e.getMessage());
            }
        }
        out.sort((a, b) -> Long.compare(a.modified, b.modified));
        return out;
    }

    /** Recursive SAF walk via DocumentsContract (no androidx DocumentFile). */
    private static List<Item> scanSafFolder(Context ctx, String treeUriString) {
        List<Item> out = new ArrayList<>();
        Uri tree = Uri.parse(treeUriString);
        String source = "saf:" + treeUriString;
        String title = folderTitleFor(ctx, source);
        String[] projection = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        ArrayDeque<String[]> stack = new ArrayDeque<>(); // {docId, depth}
        Set<String> visitedDirs = new HashSet<>();
        stack.push(new String[]{DocumentsContract.getTreeDocumentId(tree), "0"});
        while (!stack.isEmpty()) {
            if (cancelRequested) break;
            String[] cur = stack.pop();
            String docId = cur[0];
            int depth = Integer.parseInt(cur[1]);
            if (depth > 12 || !visitedDirs.add(docId)) continue;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
            try (Cursor c = ctx.getContentResolver().query(children, projection,
                    null, null, null)) {
                if (c == null) continue;
                while (c.moveToNext()) {
                    String childId = c.getString(0);
                    String name = c.isNull(1) ? "file" : c.getString(1);
                    String mime = c.isNull(2) ? "" : c.getString(2);
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        stack.push(new String[]{childId, String.valueOf(depth + 1)});
                        continue;
                    }
                    long size = c.isNull(3) ? 0 : c.getLong(3);
                    if (size <= 0) continue;
                    long modified = c.isNull(4) ? 0 : c.getLong(4);
                    Item it = new Item();
                    it.source = source;
                    it.folderTitle = title;
                    it.key = source + "|doc:" + childId + "|" + size + "|" + modified;
                    it.uri = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
                    it.name = name;
                    it.size = size;
                    it.modified = modified;
                    out.add(it);
                }
            } catch (SecurityException e) {
                setError(ctx, "Folder permission হারিয়েছে: " + title
                        + " — আবার Choose করে দাও");
            } catch (Exception e) {
                setError(ctx, "Folder scan error (" + title + "): " + e.getMessage());
            }
        }
        out.sort((a, b) -> Long.compare(a.modified, b.modified));
        return out;
    }

    // ---------- Synchronous TDLib helpers ----------
    private static TdApi.Object sendSync(TdApi.Function<?> f, long timeoutMs) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TdApi.Object> ref = new AtomicReference<>();
        boolean sent = TdClient.send(f, r -> { ref.set(r); latch.countDown(); },
                e -> {
                    TdApi.Error err = new TdApi.Error();
                    err.message = e.getMessage();
                    ref.set(err); latch.countDown();
                });
        if (!sent) return null;
        try { latch.await(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return ref.get();
    }
    private static String errorOf(TdApi.Object r) {
        if (r == null) return "Telegram response timeout";
        if (r instanceof TdApi.Error) {
            String m = ((TdApi.Error) r).message;
            return m == null ? "Telegram error" : m;
        }
        return null;
    }

    /** Waits until TDLib auth is Ready. Returns null on success, else reason. */
    private static String waitForAuth(Context ctx) {
        if (TdClient.ensureStarted() == null)
            return "TDLib load failed: " + TdClient.loadError();
        long deadline = System.currentTimeMillis() + 60_000;
        int paramAttempts = 0;
        while (System.currentTimeMillis() < deadline) {
            if (cancelRequested) return "cancelled";
            TdApi.AuthorizationState s = TdClient.authState();
            if (s instanceof TdApi.AuthorizationStateReady) return null;
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                if (++paramAttempts > 3)
                    return "Telegram setup error — Nestnix খুলে দেখো";
                try {
                    if (!TdClient.handleWaitParameters(ctx, null))
                        return "App setup incomplete (API credentials missing)";
                } catch (Exception e) {
                    return "Secure storage error: " + e.getMessage();
                }
                sleepQuiet(2000); // give TDLib time to move past this state
            } else if (s != null
                    && !(s instanceof TdApi.AuthorizationStateClosed)) {
                // WaitPhoneNumber / WaitCode / WaitPassword / registration…:
                // background backup cannot log in by itself.
                return "login needed — Nestnix খুলে login করো";
            }
            sleepQuiet(500);
        }
        return "login needed — Nestnix খুলে login করো";
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
    private static boolean sleepCancellable(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (cancelRequested) return false;
            sleepQuiet(Math.min(500, end - System.currentTimeMillis()));
        }
        return !cancelRequested;
    }

    // ---------- Backup folder (channel) discovery / creation ----------
    private static String sourceTag(String source) {
        return "Nestnix backup:" + Integer.toHexString(source.hashCode());
    }
    private static String folderPrefKey(String source) {
        return "folder_" + Integer.toHexString(source.hashCode());
    }

    private static boolean isChannel(TdApi.Chat c) {
        return c.type instanceof TdApi.ChatTypeSupergroup
                && ((TdApi.ChatTypeSupergroup) c.type).isChannel;
    }
    private static String descriptionOf(TdApi.Chat c) {
        if (!isChannel(c)) return null;
        long sgId = ((TdApi.ChatTypeSupergroup) c.type).supergroupId;
        TdApi.Object r = sendSync(new TdApi.GetSupergroupFullInfo(sgId), 30_000);
        return r instanceof TdApi.SupergroupFullInfo
                ? ((TdApi.SupergroupFullInfo) r).description : null;
    }

    /**
     * Finds the backup channel for a source before creating a new one:
     * saved id first, then the app's folder_ids + title + marker, then a
     * chat-list scan for the exact backup title with our marker.
     * Returns chatId, or 0 with last_error set.
     */
    private static long ensureBackupFolder(Context ctx, String source, String title) {
        SharedPreferences p = prefs(ctx);
        long savedId = p.getLong(folderPrefKey(source), 0);
        if (savedId != 0) {
            TdApi.Object r = sendSync(new TdApi.GetChat(savedId), 30_000);
            if (r instanceof TdApi.Chat && isChannel((TdApi.Chat) r)) return savedId;
            p.edit().remove(folderPrefKey(source)).apply();
        }
        String tag = sourceTag(source);
        // Candidates: known Nestnix folders + recent chats with backup title.
        Set<Long> candidates = new HashSet<>();
        SecureStore store = new SecureStore(ctx);
        for (String id : store.prefs().getStringSet("folder_ids", new HashSet<>())) {
            try { candidates.add(Long.parseLong(id)); } catch (Exception ignored) {}
        }
        TdApi.Object chatsR = sendSync(
                new TdApi.GetChats(new TdApi.ChatListMain(), 200), 30_000);
        if (chatsR instanceof TdApi.Chats) {
            for (long id : ((TdApi.Chats) chatsR).chatIds) candidates.add(id);
        }
        for (long id : candidates) {
            if (cancelRequested) return 0;
            TdApi.Object r = sendSync(new TdApi.GetChat(id), 30_000);
            if (!(r instanceof TdApi.Chat)) continue;
            TdApi.Chat c = (TdApi.Chat) r;
            if (!isChannel(c)) continue;
            boolean titleMatch = title.equals(c.title);
            if (!titleMatch && (c.title == null
                    || !c.title.startsWith("Nestnix Backup"))) continue;
            String desc = descriptionOf(c);
            if (desc != null && (desc.contains(tag)
                    || (titleMatch && desc.contains(MARKER)))) {
                saveFolderId(ctx, source, c.id);
                return c.id;
            }
        }
        TdApi.Object r = sendSync(new TdApi.CreateNewSupergroupChat(title, false, true,
                MARKER + " — auto backup (" + tag + ")", null, 0, false), 60_000);
        if (r instanceof TdApi.Chat) {
            long id = ((TdApi.Chat) r).id;
            saveFolderId(ctx, source, id);
            return id;
        }
        setError(ctx, "Backup folder তৈরি হয়নি: " + errorOf(r));
        return 0;
    }
    private static void saveFolderId(Context ctx, String source, long chatId) {
        prefs(ctx).edit().putLong(folderPrefKey(source), chatId).apply();
        // Also register as a normal Nestnix folder so it shows in the app.
        SecureStore store = new SecureStore(ctx);
        Set<String> ids = new HashSet<>(
                store.prefs().getStringSet("folder_ids", new HashSet<>()));
        ids.add(String.valueOf(chatId));
        store.prefs().edit().putStringSet("folder_ids", ids).apply();
    }

    // ---------- Upload with send-success tracking ----------
    /** Buffers UpdateMessageSendSucceeded/Failed by temporary message id, so
     *  an update that beats the SendMessage response is not lost. */
    static final class SendTracker implements TdClient.Listener {
        final Map<Long, String> results = new ConcurrentHashMap<>(); // id -> "" ok / error
        final Map<Long, Long> finalIds = new ConcurrentHashMap<>(); // temp id -> final id
        final Map<Long, CountDownLatch> waiters = new ConcurrentHashMap<>();
        @Override public void onUpdate(TdApi.Object update) {
            long oldId; String result; TdApi.Message message;
            if (update instanceof TdApi.UpdateMessageSendSucceeded) {
                TdApi.UpdateMessageSendSucceeded s =
                        (TdApi.UpdateMessageSendSucceeded) update;
                oldId = s.oldMessageId; message = s.message; result = "";
            } else if (update instanceof TdApi.UpdateMessageSendFailed) {
                TdApi.UpdateMessageSendFailed f =
                        (TdApi.UpdateMessageSendFailed) update;
                oldId = f.oldMessageId; message = f.message;
                result = f.error != null && f.error.message != null
                        ? f.error.message : "send failed";
            } else return;
            if (message != null) finalIds.put(oldId, message.id);
            results.put(oldId, result);
            CountDownLatch latch = waiters.get(oldId);
            if (latch != null) latch.countDown();
        }
        /** @return "" on success, error text on failure, null on timeout/cancel. */
        String awaitResult(Context ctx, long tempId, long timeoutMs) {
            String done = results.get(tempId);
            if (done != null) return done;
            CountDownLatch latch = new CountDownLatch(1);
            waiters.put(tempId, latch);
            long deadline = System.currentTimeMillis() + timeoutMs;
            try {
                while (System.currentTimeMillis() < deadline) {
                    done = results.get(tempId);
                    if (done != null) return done;
                    if (cancelRequested) return null;
                    if (wifiOnly(ctx) && !onWifi(ctx)) return null; // paused by rule
                    latch.await(1, TimeUnit.SECONDS);
                }
                return results.get(tempId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } finally {
                waiters.remove(tempId);
            }
        }
    }

    private static File copyToCache(Context ctx, Item it) throws Exception {
        String safeName = it.name.replace('/', '_').replace('\\', '_');
        if (safeName.isEmpty()) safeName = "file";
        // Unique subdir keeps the original filename as the basename, which is
        // what TDLib uses as the document file name.
        File dir = new File(ctx.getCacheDir(),
                "autobackup_" + System.currentTimeMillis());
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File tmp = new File(dir, safeName);
        try (InputStream in = ctx.getContentResolver().openInputStream(it.uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IllegalStateException("cannot open file");
            byte[] buf = new byte[64 * 1024]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return tmp;
    }

    /** One upload attempt. @return "" success, else error text. */
    private static String uploadOnce(Context ctx, Item it, long chatId,
                                     SendTracker tracker) {
        File tmp = null;
        long tempId = 0;
        Transfers.Entry te = Transfers.add(it.name, "backup", it.size);
        te.onPause = () -> { requestCancel(); te.state = Transfers.PAUSED; };
        te.onCancel = () -> { requestCancel();
                Transfers.finish(te, Transfers.CANCELLED); };
        try {
            tmp = copyToCache(ctx, it);
            TdApi.InputMessageContent content = new TdApi.InputMessageDocument(
                    new TdApi.InputDocument(
                            new TdApi.InputFileLocal(tmp.getAbsolutePath()), null, true),
                    new TdApi.FormattedText(it.name, new TdApi.TextEntity[0]));
            TdApi.Object r = sendSync(new TdApi.SendMessage(
                    chatId, null, null, null, null, content), 60_000);
            if (!(r instanceof TdApi.Message)) return errorOf(r);
            TdApi.Message msg = (TdApi.Message) r;
            tempId = msg.id;
            if (msg.content instanceof TdApi.MessageDocument)
                te.fileId = ((TdApi.MessageDocument) msg.content).document.document.id;
            if (msg.sendingState == null) {
                Transfers.finish(te, Transfers.DONE);
                return ""; // already sent
            }
            if (msg.sendingState instanceof TdApi.MessageSendingStateFailed) {
                TdApi.Error e = ((TdApi.MessageSendingStateFailed) msg.sendingState).error;
                return e != null && e.message != null ? e.message : "send failed";
            }
            // Pending: the file is still uploading. Only the succeeded update
            // proves Telegram has it. Generous timeout scaled by size.
            long timeout = Math.min(TimeUnit.HOURS.toMillis(4),
                    TimeUnit.MINUTES.toMillis(30) + it.size / (50L * 1024 * 1024)
                            * TimeUnit.MINUTES.toMillis(1));
            Thread poller = new Thread(() -> {
                while (te.state == Transfers.ACTIVE) {
                    try { Thread.sleep(800); } catch (Exception e) { return; }
                    if (te.fileId == 0) continue;
                    TdClient.send(new TdApi.GetFile(te.fileId), fr -> {
                        if (fr instanceof TdApi.File
                                && ((TdApi.File) fr).remote != null)
                            Transfers.progress(te,
                                    ((TdApi.File) fr).remote.uploadedSize);
                    });
                }
            });
            poller.setDaemon(true);
            poller.start();
            String result = tracker.awaitResult(ctx, tempId, timeout);
            if (result != null && result.isEmpty())
                Transfers.finish(te, Transfers.DONE);
            else if (te.state == Transfers.ACTIVE)
                Transfers.finish(te, "cancelled".equals(result)
                        || "wifi-lost".equals(result)
                        ? Transfers.PAUSED : Transfers.FAILED);
            if (result == null) {
                // Cancelled / Wi-Fi lost / timed out: best-effort delete of the
                // still-sending message so it does not finish later unmarked
                // (which would duplicate on the next run).
                sendSync(new TdApi.DeleteMessages(chatId, new long[]{tempId}, true),
                        15_000);
                return cancelRequested ? "cancelled"
                        : (wifiOnly(ctx) && !onWifi(ctx)) ? "wifi-lost" : "upload timeout";
            }
            if (!result.isEmpty()) {
                // Clean the failed message out of the channel before retrying
                // (its final id may differ from the temporary id).
                long deleteId = tracker.finalIds.getOrDefault(tempId, tempId);
                sendSync(new TdApi.DeleteMessages(chatId, new long[]{deleteId}, true),
                        15_000);
            }
            return result;
        } catch (Exception e) {
            return e.getMessage() == null ? "upload error" : e.getMessage();
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                File parent = tmp.getParentFile();
                if (parent != null) //noinspection ResultOfMethodCallIgnored
                    parent.delete();
            }
        }
    }

    // ---------- Main run ----------
    public interface Progress { void onProgress(int done, int total, String name); }

    /**
     * Runs one backup pass on the calling thread (service / job thread).
     * @return true if everything pending was backed up (or nothing to do);
     *         false if it stopped early (cancel, Wi-Fi, login, errors) —
     *         the job should then be rescheduled.
     */
    public static boolean runBackup(Context ctx, Progress progress) {
        Context app = ctx.getApplicationContext();
        if (!RUNNING.compareAndSet(false, true)) return true; // already running
        cancelRequested = false;
        SendTracker tracker = new SendTracker();
        try {
            prefs(app).edit().putLong("last_run_ms", System.currentTimeMillis()).apply();
            if (!anyEnabled(app)) { setPending(app, 0); return true; }
            if (wifiOnly(app) && !onWifi(app)) {
                setError(app, "Wi-Fi-এর অপেক্ষায় আছে (Wi-Fi only চালু)");
                scheduleOneOff(app);
                return false;
            }
            String authError = waitForAuth(app);
            if (authError != null) {
                if (!"cancelled".equals(authError)) setError(app, authError);
                return false;
            }
            // Scan
            liveStatus = "🔍 Scan হচ্ছে…";
            if (progress != null) progress.onProgress(0, 0, "Scan হচ্ছে…");
            List<Item> scanned = new ArrayList<>();
            if (mediaSourceEnabled(app)) {
                if (hasMediaPermission(app)) scanned.addAll(scanMediaStore(app));
                else setError(app,
                        "Media permission নেই — Settings থেকে Auto Backup আবার চালু করো");
            }
            for (String tree : safFolders(app)) scanned.addAll(scanSafFolder(app, tree));

            Set<String> done = doneSet(app);
            Map<String, List<Item>> bySource = new LinkedHashMap<>();
            int pendingTotal = 0;
            for (Item it : scanned) {
                if (done.contains(it.key)) continue;
                bySource.computeIfAbsent(it.source, k -> new ArrayList<>()).add(it);
                pendingTotal++;
            }
            setPending(app, pendingTotal);
            if (pendingTotal == 0) {
                setError(app, "");
                liveStatus = "";
                return true;
            }

            TdClient.addListener(tracker);
            java.util.concurrent.atomic.AtomicInteger doneCounter =
                    new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger failedCounter =
                    new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicBoolean wifiLost =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final int pendingTotalF = pendingTotal;
            int parallel = Math.max(1, Math.min(4,
                    prefs(app).getInt("parallel", 3)));
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(parallel);
            java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (Map.Entry<String, List<Item>> entry : bySource.entrySet()) {
                if (cancelRequested) break;
                String source = entry.getKey();
                List<Item> items = entry.getValue();
                long chatId = ensureBackupFolder(app, source, items.get(0).folderTitle);
                if (chatId == 0) { failedCounter.addAndGet(items.size()); continue; }
                for (Item it : items) {
                    futures.add(pool.submit(() -> {
                        if (cancelRequested || wifiLost.get()) return;
                        if (wifiOnly(app) && !onWifi(app)) { wifiLost.set(true); return; }
                        liveStatus = "⬆️ Backup (" + parallel + " parallel) "
                                + doneCounter.get() + "/" + pendingTotalF
                                + " — " + it.name;
                        if (progress != null)
                            progress.onProgress(doneCounter.get(), pendingTotalF, it.name);
                        String error = "unknown";
                        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                            error = uploadOnce(app, it, chatId, tracker);
                            if (error.isEmpty()) break;
                            if ("cancelled".equals(error)) break;
                            if ("wifi-lost".equals(error)) { wifiLost.set(true); break; }
                            if (attempt < MAX_ATTEMPTS
                                    && !sleepCancellable(attempt * 10_000L)) break;
                        }
                        if (error.isEmpty()) {
                            markDone(app, it.key);
                            setPending(app, pendingTotalF - doneCounter.incrementAndGet());
                        } else if (!"cancelled".equals(error)
                                && !"wifi-lost".equals(error)) {
                            failedCounter.incrementAndGet();
                            setError(app, it.name + ": " + error);
                        }
                    }));
                }
            }
            pool.shutdown();
            for (java.util.concurrent.Future<?> f : futures) {
                try { f.get(); } catch (Exception ignored) {}
            }
            int doneThisRun = doneCounter.get();
            int failed = failedCounter.get();
            if (wifiLost.get()) {
                setError(app, "Wi-Fi চলে গেছে — Wi-Fi এলে আবার চলবে");
                scheduleOneOff(app);
                setPending(app, pendingTotal - doneThisRun);
                return false;
            }
            setPending(app, pendingTotal - doneThisRun);
            if (cancelRequested) {
                setError(app, "Backup pause করা হয়েছে — পরে আবার চলবে");
                return false;
            }
            if (failed == 0) setError(app, "");
            if (progress != null)
                progress.onProgress(doneThisRun, pendingTotal, "");
            return failed == 0;
        } finally {
            TdClient.removeListener(tracker);
            liveStatus = "";
            RUNNING.set(false);
            schedulePeriodic(app);
        }
    }
}
