package com.eshan.nestnix;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * In-app media viewer/player.
 *
 * Online preview & streaming: the file is downloaded by TDLib into its
 * app-private directory (getFilesDir()/tdlib) and played/viewed from
 * there — nothing is written to Downloads/ or MediaStore, so previews
 * and streams never appear in the phone gallery.
 *
 * Streaming starts as soon as enough of the file prefix is downloaded
 * and keeps buffering in the background; seeking is clamped to the
 * downloaded portion until the download completes.
 */
public class MediaActivity extends Activity {
    public static class Entry {
        public int fileId;
        public String name = "";
        public String kind = "doc"; // photo | video | audio | doc
        public long size;
        public String localPath;    // offline copy, if any
        public byte[] miniThumb;
        public Entry() {}
        public Entry(int fileId, String name, String kind, long size,
                     String localPath, byte[] miniThumb) {
            this.fileId = fileId; this.name = name; this.kind = kind;
            this.size = size; this.localPath = localPath; this.miniThumb = miniThumb;
        }
    }

    /** Playlist handed over from MainActivity (photo swipe). */
    public static List<Entry> playlist = new ArrayList<>();
    public static int startIndex = 0;
    public static boolean slideshow = false;
    private long lastBytes = 0;
    private long lastBytesAt = 0;
    private double speedBps = 0;
    private String resumeKey() {
        return "resume_" + (cur == null ? "" : cur.name + "_" + cur.size);
    }
    private void saveResume() {
        try {
            if (player != null && playerPrepared && cur != null
                    && ("video".equals(cur.kind) || "audio".equals(cur.kind))) {
                int pos = player.getCurrentPosition();
                int dur = player.getDuration();
                if (dur > 0 && pos > 3000 && pos < dur - 5000)
                    getSharedPreferences("nestnix_secure", MODE_PRIVATE).edit()
                            .putInt(resumeKey(), pos).apply();
                else if (dur > 0 && pos >= dur - 5000)
                    getSharedPreferences("nestnix_secure", MODE_PRIVATE).edit()
                            .remove(resumeKey()).apply();
            }
        } catch (Exception ignored) {}
    }

    private static final int BG = Color.parseColor("#0B0F16");
    private static final int FG = Color.WHITE;
    private static final int DIM = Color.parseColor("#A8B3C2");
    private static final int ACCENT = Color.parseColor("#1593E6");

    private Entry cur;
    private int index;
    private FrameLayout stage;
    private TextView titleView;
    private TextView statusView;
    private ZoomImageView photoView;
    private SurfaceView surfaceView;
    private LinearLayout controls;
    private TextView playBtn;
    private TextView timeView;
    private SeekBar seekBar;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Download / streaming state
    private long downloadedBytes = 0;
    private boolean downloadComplete = false;
    private String localPath = null;
    private long startThreshold = 0;
    private boolean playerStarted = false;
    private boolean playerPrepared = false;
    private MediaPlayer player;
    private boolean surfaceReady = false;
    private boolean userPaused = false;
    private float speed = 1f;
    private boolean landscape = false;
    private int pdfPage = 0;
    private PdfRenderer pdfRenderer;
    private ParcelFileDescriptor pdfFd;

    private final TdClient.Listener tdListener = obj -> {
        if (obj instanceof TdApi.UpdateFile) {
            TdApi.File f = ((TdApi.UpdateFile) obj).file;
            if (cur != null && f.id == cur.fileId)
                runOnUiThread(() -> onFileProgress(f));
        }
    };

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (playlist == null || playlist.isEmpty()) {
            playlist = new ArrayList<>();
            Entry e = new Entry();
            e.fileId = getIntent().getIntExtra("fileId", 0);
            e.name = getIntent().getStringExtra("name");
            e.kind = getIntent().getStringExtra("kind");
            e.size = getIntent().getLongExtra("size", 0);
            e.localPath = getIntent().getStringExtra("localPath");
            playlist.add(e);
            startIndex = 0;
        }
        index = Math.max(0, Math.min(startIndex, playlist.size() - 1));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(10), dp(12), dp(6));
        TextView back = btn("‹", 30);
        back.setOnClickListener(v -> finish());
        top.addView(back);
        titleView = new TextView(this);
        titleView.setTextColor(FG);
        titleView.setTextSize(16);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(titleView);
        TextView rotate = btn("⟳", 22);
        rotate.setOnClickListener(v -> toggleRotate());
        top.addView(rotate);
        outer.addView(top);

        stage = new FrameLayout(this);
        stage.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
        outer.addView(stage);

        statusView = new TextView(this);
        statusView.setTextColor(DIM);
        statusView.setTextSize(13);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(16), dp(6), dp(16), dp(2));
        outer.addView(statusView);

        controls = buildControls();
        outer.addView(controls);
        setContentView(outer);

        TdClient.addListener(tdListener);
        show(index);
    }

    private TextView btn(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(Tr.t(this, s));
        t.setTextColor(FG);
        t.setTextSize(sp);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        return t;
    }

    private LinearLayout buildControls() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(4), dp(14), dp(14));
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {}
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) { seekToFraction(sb.getProgress() / 1000f); }
        });
        c.addView(seekBar);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView prevBtn = btn("⏮", 22);
        prevBtn.setOnClickListener(v -> step(-1));
        row.addView(prevBtn);
        playBtn = btn("▶", 26);
        playBtn.setOnClickListener(v -> togglePlay());
        row.addView(playBtn);
        TextView nextBtn = btn("⏭", 22);
        nextBtn.setOnClickListener(v -> step(1));
        row.addView(nextBtn);
        timeView = new TextView(this);
        timeView.setTextColor(FG);
        timeView.setTextSize(14);
        timeView.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(timeView);
        TextView speedBtn = btn("1×", 15);
        speedBtn.setOnClickListener(v -> {
            float[] speeds = {1f, 1.25f, 1.5f, 2f, 0.5f};
            int i = 0;
            for (int k = 0; k < speeds.length; k++) if (speeds[k] == speed) i = k;
            speed = speeds[(i + 1) % speeds.length];
            speedBtn.setText((speed == (int) speed ? String.valueOf((int) speed) : String.valueOf(speed)) + "×");
            applySpeed();
        });
        row.addView(speedBtn);
        c.addView(row);
        return c;
    }

    private void step(int dir) {
        int next = index + dir;
        if (next < 0 || next >= playlist.size()) {
            Toast.makeText(this, Tr.t(this, dir > 0 ? "শেষ file" : "প্রথম file"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        saveResume();
        show(next);
    }
    private void toggleRotate() {
        landscape = !landscape;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    // ---------- Entry display ----------
    private void show(int i) {
        releasePlayer();
        closePdf();
        index = i;
        cur = playlist.get(i);
        titleView.setText(cur.name);
        downloadedBytes = 0;
        downloadComplete = false;
        localPath = null;
        playerStarted = false;
        playerPrepared = false;
        userPaused = false;
        pdfPage = 0;
        stage.removeAllViews();
        photoView = null;
        surfaceView = null;
        boolean isPlayer = "video".equals(cur.kind) || "audio".equals(cur.kind);
        controls.setVisibility(isPlayer ? View.VISIBLE : View.GONE);
        playBtn.setText("▶");
        seekBar.setProgress(0);
        seekBar.setSecondaryProgress(0);
        timeView.setText("");

        if (cur.localPath != null && new File(cur.localPath).exists()) {
            // Offline copy inside the app — no network needed.
            localPath = cur.localPath;
            downloadComplete = true;
            downloadedBytes = cur.size;
            setStatus("⬇ Offline copy • অ্যাপের ভেতরেই আছে, gallery-তে নেই");
            onLocalReady();
            return;
        }
        setStatus("লোড হচ্ছে…");
        if ("photo".equals(cur.kind) && cur.miniThumb != null) {
            Bitmap mini = BitmapFactory.decodeByteArray(cur.miniThumb, 0, cur.miniThumb.length);
            if (mini != null) {
                photoView = new ZoomImageView(this);
                photoView.setImageBitmap(mini);
                photoView.swipeListener = dir -> swipePhoto(dir);
                stage.addView(photoView, new FrameLayout.LayoutParams(-1, -1));
            }
        }
        if ("audio".equals(cur.kind)) showAudioCover();
        if ("video".equals(cur.kind)) setupSurface();
        startDownload();
    }

    private void showAudioCover() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        if (cur.miniThumb != null) {
            Bitmap mini = BitmapFactory.decodeByteArray(cur.miniThumb, 0, cur.miniThumb.length);
            if (mini != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(mini);
                iv.setLayoutParams(new LinearLayout.LayoutParams(dp(220), dp(220)));
                box.addView(iv);
            }
        }
        TextView note = new TextView(this);
        note.setText("🎵");
        note.setTextSize(72);
        note.setGravity(Gravity.CENTER);
        box.addView(note);
        TextView name = new TextView(this);
        name.setText(cur.name);
        name.setTextColor(FG);
        name.setTextSize(17);
        name.setGravity(Gravity.CENTER);
        name.setPadding(dp(24), dp(10), dp(24), 0);
        box.addView(name);
        stage.addView(box, new FrameLayout.LayoutParams(-1, -1));
    }

    private void setupSurface() {
        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder h) {
                surfaceReady = true;
                if (player != null) player.setDisplay(h);
                maybeStartPlayer();
            }
            public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) {}
            public void surfaceDestroyed(SurfaceHolder h) { surfaceReady = false; }
        });
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -1);
        p.gravity = Gravity.CENTER;
        stage.addView(surfaceView, p);
    }

    private void startDownload() {
        startThreshold = Math.min(cur.size > 0 ? cur.size : Long.MAX_VALUE,
                Math.max(512L * 1024, cur.size / 33));
        TdClient.send(new TdApi.GetFile(cur.fileId), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                runOnUiThread(() -> onFileProgress(f));
            }
        });
        TdClient.send(new TdApi.DownloadFile(cur.fileId, 32, 0, 0, false), r -> {
            if (r instanceof TdApi.File) {
                TdApi.File f = (TdApi.File) r;
                runOnUiThread(() -> onFileProgress(f));
            } else if (r instanceof TdApi.Error) {
                runOnUiThread(() -> setStatus("Download error: " + ((TdApi.Error) r).message));
            }
        });
    }

    private void onFileProgress(TdApi.File f) {
        if (f.local == null) return;
        if (f.local.path != null && !f.local.path.isEmpty()) localPath = f.local.path;
        long prevBytes = downloadedBytes;
        downloadedBytes = Math.max(downloadedBytes, f.local.downloadedPrefixSize);
        long now = System.currentTimeMillis();
        if (lastBytesAt > 0 && now > lastBytesAt && downloadedBytes > lastBytes) {
            double inst = (downloadedBytes - lastBytes) * 1000.0 / (now - lastBytesAt);
            speedBps = speedBps == 0 ? inst : speedBps * 0.6 + inst * 0.4;
        }
        if (downloadedBytes != lastBytes) { lastBytes = downloadedBytes; lastBytesAt = now; }
        if (f.local.isDownloadingCompleted) {
            downloadComplete = true;
            downloadedBytes = cur.size > 0 ? cur.size : downloadedBytes;
        }
        updateBufferUi();
        if ("video".equals(cur.kind) || "audio".equals(cur.kind)) {
            maybeStartPlayer();
        } else if (downloadComplete) {
            onLocalReady();
        } else if (cur.size > 0) {
            setStatus("লোড হচ্ছে… " + (downloadedBytes * 100 / cur.size) + "%");
        }
    }

    private void updateBufferUi() {
        if (cur.size > 0)
            seekBar.setSecondaryProgress((int) Math.min(1000, downloadedBytes * 1000 / cur.size));
        if (!downloadComplete && ("video".equals(cur.kind) || "audio".equals(cur.kind))
                && cur.size > 0 && playerPrepared) {
            String eta = speedBps > 1024
                    ? " • " + String.format(Locale.US, "%.1f MB/s", speedBps / 1048576.0)
                      + " • বাকি ~" + Math.max(1,
                            (cur.size - downloadedBytes) / (long) speedBps) + "s"
                    : "";
            setStatus("Streaming… buffered " + (downloadedBytes * 100 / cur.size) + "%" + eta);
        }
        if (downloadComplete && playerPrepared) setStatus("");
    }

    // ---------- Photo / PDF / text ----------
    private void onLocalReady() {
        if (localPath == null) return;
        switch (cur.kind) {
            case "photo": showPhotoFile(localPath); break;
            case "video":
                if (surfaceView == null) setupSurface();
                maybeStartPlayer();
                break;
            case "audio":
                if (stage.getChildCount() == 0) showAudioCover();
                maybeStartPlayer();
                break;
            default:
                if (isPdf()) showPdf(localPath);
                else if (isText()) showText(localPath);
                else showDocInfo();
        }
    }

    private boolean isPdf() {
        return cur.name != null && cur.name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }
    private boolean isText() {
        if (cur.name == null || cur.size > 2L * 1024 * 1024) return false;
        String n = cur.name.toLowerCase(Locale.ROOT);
        return n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".json")
                || n.endsWith(".log") || n.endsWith(".csv");
    }

    private void showPhotoFile(String path) {
        new Thread(() -> {
            Bitmap bmp = decodeSampled(path, 2048);
            runOnUiThread(() -> {
                if (bmp == null) { setStatus("ছবিটা খোলা গেল না"); return; }
                if (photoView == null) {
                    photoView = new ZoomImageView(this);
                    photoView.swipeListener = dir -> swipePhoto(dir);
                    stage.addView(photoView, new FrameLayout.LayoutParams(-1, -1));
                }
                photoView.setImageBitmap(bmp);
                setStatus(playlist.size() > 1
                        ? (index + 1) + " / " + playlist.size() + " • swipe = পরের ছবি • pinch = zoom"
                        : "Pinch করে zoom করো");
                if (slideshow) {
                    handler.postDelayed(() -> {
                        if (slideshow && index + 1 < playlist.size()) show(index + 1);
                        else slideshow = false;
                    }, 3500);
                }
            });
        }).start();
    }

    private Bitmap decodeSampled(String path, int maxDim) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        while (o.outWidth / sample > maxDim || o.outHeight / sample > maxDim) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, o2);
    }

    private void swipePhoto(int dir) {
        int next = index + dir;
        if (next < 0 || next >= playlist.size()) return;
        if (!"photo".equals(playlist.get(next).kind)) return;
        show(next);
    }

    private void showPdf(String path) {
        try {
            pdfFd = ParcelFileDescriptor.open(new File(path),
                    ParcelFileDescriptor.MODE_READ_ONLY);
            pdfRenderer = new PdfRenderer(pdfFd);
            renderPdfPage();
        } catch (Exception e) {
            setStatus("PDF খোলা গেল না: " + e.getMessage());
        }
    }

    private void renderPdfPage() {
        if (pdfRenderer == null) return;
        pdfPage = Math.max(0, Math.min(pdfPage, pdfRenderer.getPageCount() - 1));
        try (PdfRenderer.Page page = pdfRenderer.openPage(pdfPage)) {
            int w = Math.min(1600, page.getWidth() * 2);
            int h = (int) ((long) w * page.getHeight() / Math.max(1, page.getWidth()));
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            if (photoView == null) {
                photoView = new ZoomImageView(this);
                photoView.swipeListener = dir -> { pdfPage += dir; renderPdfPage(); };
                stage.addView(photoView, new FrameLayout.LayoutParams(-1, -1));
            }
            photoView.setImageBitmap(bmp);
            setStatus("PDF • পৃষ্ঠা " + (pdfPage + 1) + " / " + pdfRenderer.getPageCount()
                    + " • swipe = পরের পৃষ্ঠা");
        } catch (Exception e) {
            setStatus("PDF পৃষ্ঠা খোলা গেল না");
        }
    }

    private void closePdf() {
        try { if (pdfRenderer != null) pdfRenderer.close(); } catch (Exception ignored) {}
        try { if (pdfFd != null) pdfFd.close(); } catch (Exception ignored) {}
        pdfRenderer = null; pdfFd = null;
    }

    private void showText(String path) {
        new Thread(() -> {
            String text;
            try (FileInputStream in = new FileInputStream(path)) {
                byte[] buf = new byte[(int) Math.min(in.available(), 512 * 1024)];
                int n = in.read(buf);
                text = new String(buf, 0, Math.max(0, n), StandardCharsets.UTF_8);
            } catch (Exception e) {
                text = "পড়া গেল না: " + e.getMessage();
            }
            final String t = text;
            runOnUiThread(() -> {
                ScrollView sv = new ScrollView(this);
                TextView tv = new TextView(this);
                tv.setText(t);
                tv.setTextColor(FG);
                tv.setTextSize(14);
                tv.setPadding(dp(18), dp(14), dp(18), dp(14));
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                stage.addView(sv, new FrameLayout.LayoutParams(-1, -1));
                setStatus("");
            });
        }).start();
    }

    private void showDocInfo() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextView icon = new TextView(this);
        icon.setText("📄");
        icon.setTextSize(64);
        icon.setGravity(Gravity.CENTER);
        box.addView(icon);
        TextView msg = new TextView(this);
        msg.setText(Tr.t(this, "এই file-টার preview হয় না।\nLong-press করে Offline করে রাখো,\nবা Save to phone দিয়ে বাইরে নাও।"));
        msg.setTextColor(DIM);
        msg.setTextSize(15);
        msg.setGravity(Gravity.CENTER);
        box.addView(msg);
        stage.addView(box, new FrameLayout.LayoutParams(-1, -1));
        setStatus("");
    }

    // ---------- Streaming player ----------
    private void maybeStartPlayer() {
        if (playerStarted || localPath == null) return;
        if ("video".equals(cur.kind) && !surfaceReady) return;
        boolean enough = downloadComplete || downloadedBytes >= startThreshold;
        if (!enough) {
            if (cur.size > 0)
                setStatus("Buffering… " + (downloadedBytes * 100 / cur.size) + "%");
            return;
        }
        playerStarted = true;
        try {
            player = new MediaPlayer();
            player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            if ("video".equals(cur.kind) && surfaceView != null)
                player.setDisplay(surfaceView.getHolder());
            player.setDataSource(localPath);
            player.setOnPreparedListener(mp -> {
                playerPrepared = true;
                applySpeed();
                int resume = getSharedPreferences("nestnix_secure", MODE_PRIVATE)
                        .getInt(resumeKey(), 0);
                if (resume > 3000 && mp.getDuration() > resume + 5000) {
                    mp.seekTo(resume);
                    setStatus("⏩ আগের জায়গা থেকে চলছে (" + fmtTime(resume) + ")");
                }
                if (!userPaused) mp.start();
                playBtn.setText(mp.isPlaying() ? "⏸" : "▶");
                updateBufferUi();
                handler.post(tick);
                if ("audio".equals(cur.kind)) showAudioNotification();
            });
            player.setOnCompletionListener(mp -> {
                playBtn.setText("▶");
                seekBar.setProgress(1000);
                cancelAudioNotification();
                getSharedPreferences("nestnix_secure", MODE_PRIVATE).edit()
                        .remove(resumeKey()).apply();
                if (index + 1 < playlist.size()) step(1);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (!downloadComplete) {
                    // Not enough buffered yet (e.g. moov atom at file end):
                    // wait for more data, then retry.
                    releasePlayerOnly();
                    playerStarted = false;
                    playerPrepared = false;
                    startThreshold = Math.min(cur.size > 0 ? cur.size : Long.MAX_VALUE,
                            Math.max(startThreshold * 2, downloadedBytes + 1024L * 1024));
                    setStatus("Buffering আরও হচ্ছে…");
                    maybeStartPlayer();
                } else {
                    setStatus("⚠️ এই format/codec ফোনে play হয় না (.ts/.mkv-এর কিছু codec)। Offline করে অন্য player-এ চালাতে পারো।");
                    playBtn.setText("▶");
                }
                return true;
            });
            player.prepareAsync();
            setStatus("Streaming শুরু হচ্ছে…");
        } catch (Exception e) {
            playerStarted = false;
            setStatus("Play করা গেল না: " + e.getMessage());
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null && playerPrepared) {
                try {
                    int dur = player.getDuration();
                    int pos = player.getCurrentPosition();
                    if (dur > 0) {
                        seekBar.setProgress(pos * 1000 / dur);
                        timeView.setText(fmtTime(pos) + " / " + fmtTime(dur));
                    }
                    playBtn.setText(player.isPlaying() ? "⏸" : "▶");
                    saveResume();
                } catch (Exception ignored) {}
                handler.postDelayed(this, 500);
            }
        }
    };

    private String fmtTime(int ms) {
        int s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void togglePlay() {
        if (player == null || !playerPrepared) {
            userPaused = false;
            maybeStartPlayer();
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            userPaused = true;
            playBtn.setText("▶");
        } else {
            player.start();
            userPaused = false;
            playBtn.setText("⏸");
            handler.post(tick);
        }
    }

    private void seekToFraction(float frac) {
        if (player == null || !playerPrepared) return;
        int dur = player.getDuration();
        if (dur <= 0) return;
        long target = (long) (frac * dur);
        if (!downloadComplete && cur.size > 0) {
            long maxSeek = (long) ((double) downloadedBytes / cur.size * dur) - 2000;
            if (target > maxSeek) {
                target = Math.max(0, maxSeek);
                Toast.makeText(this, Tr.t(this, "ওই অংশটা এখনো buffer হয়নি"), Toast.LENGTH_SHORT).show();
            }
        }
        player.seekTo((int) target);
    }

    private void applySpeed() {
        if (player != null && playerPrepared) {
            try { player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed)); }
            catch (Exception ignored) {}
        }
    }

    private void releasePlayerOnly() {
        handler.removeCallbacks(tick);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void releasePlayer() {
        releasePlayerOnly();
        playerStarted = false;
        playerPrepared = false;
        cancelAudioNotification();
    }

    // Audio keeps playing when the screen is left; a small notification
    // brings the user back. Stops when the player is released.
    private void showAudioNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(
                    "nestnix_audio", "Nestnix audio", NotificationManager.IMPORTANCE_LOW));
            Intent open = new Intent(this, MediaActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 7, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "nestnix_audio")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle("🎵 " + cur.name)
                    .setContentText("Nestnix-এ বাজছে")
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            nm.notify(77, n);
        } catch (Exception ignored) {}
    }

    private void cancelAudioNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(77);
        } catch (Exception ignored) {}
    }

    private void setStatus(String s) { statusView.setText(Tr.t(this, s)); }

    @Override protected void onPause() {
        super.onPause();
        saveResume();
        // Video pauses with the screen; audio keeps playing in background.
        if ("video".equals(cur.kind) && player != null && playerPrepared
                && player.isPlaying()) {
            player.pause();
            playBtn.setText("▶");
        }
    }

    @Override protected void onDestroy() {
        saveResume();
        slideshow = false;
        TdClient.removeListener(tdListener);
        releasePlayer();
        closePdf();
        super.onDestroy();
    }

    /** Pinch-zoom / pan image view with horizontal swipe at fit scale. */
    static class ZoomImageView extends View {
        interface SwipeListener { void onSwipe(int dir); }
        SwipeListener swipeListener;
        private Bitmap bitmap;
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private float fitScale = 1f;
        private float scale = 1f;
        private float lastX, lastY, downX, downY;
        private boolean moved;
        private final ScaleGestureDetector scaler;
        private final GestureDetector tapper;

        ZoomImageView(Activity ctx) {
            super(ctx);
            scaler = new ScaleGestureDetector(ctx,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScale(ScaleGestureDetector d) {
                            float ns = Math.max(fitScale, Math.min(fitScale * 6, scale * d.getScaleFactor()));
                            matrix.postScale(ns / scale, ns / scale, d.getFocusX(), d.getFocusY());
                            scale = ns;
                            invalidate();
                            return true;
                        }
                    });
            tapper = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDoubleTap(MotionEvent e) {
                    if (scale > fitScale * 1.05f) fit();
                    else {
                        float ns = fitScale * 2.5f;
                        matrix.postScale(ns / scale, ns / scale, e.getX(), e.getY());
                        scale = ns;
                    }
                    invalidate();
                    return true;
                }
            });
        }

        void setImageBitmap(Bitmap b) {
            bitmap = b;
            fit();
            invalidate();
        }

        private void fit() {
            if (bitmap == null || getWidth() == 0) { scale = fitScale = 1f; matrix.reset(); return; }
            fitScale = Math.min((float) getWidth() / bitmap.getWidth(),
                    (float) getHeight() / bitmap.getHeight());
            scale = fitScale;
            matrix.reset();
            matrix.postScale(fitScale, fitScale);
            matrix.postTranslate((getWidth() - bitmap.getWidth() * fitScale) / 2f,
                    (getHeight() - bitmap.getHeight() * fitScale) / 2f);
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            fit();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap != null) canvas.drawBitmap(bitmap, matrix, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            scaler.onTouchEvent(e);
            tapper.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = downX = e.getX(); lastY = downY = e.getY(); moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() == 1) {
                        float dx = e.getX() - lastX, dy = e.getY() - lastY;
                        if (Math.abs(e.getX() - downX) + Math.abs(e.getY() - downY) > 24) moved = true;
                        if (scale > fitScale * 1.05f) {
                            matrix.postTranslate(dx, dy);
                            invalidate();
                        }
                        lastX = e.getX(); lastY = e.getY();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (moved && scale <= fitScale * 1.05f && swipeListener != null) {
                        float dx = e.getX() - downX;
                        if (Math.abs(dx) > 90 && Math.abs(dx) > Math.abs(e.getY() - downY) * 1.5f)
                            swipeListener.onSwipe(dx < 0 ? 1 : -1);
                    }
                    break;
            }
            return true;
        }
    }
}
