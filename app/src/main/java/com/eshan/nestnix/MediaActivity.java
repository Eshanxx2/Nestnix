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
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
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
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;

import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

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
        public int previewFileId; // larger photo size / video poster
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
                int pos = (int) player.getCurrentPosition();
                int dur = (int) player.getDuration();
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
    private ExoPlayer player;
    private final AtomicBoolean sourceCancelled = new AtomicBoolean(false);
    private LinearLayout loadingOverlay;
    private TextView loadingText;
    private LinearLayout errorOverlay;
    private boolean wantPlayWhenReady = true;
    private long pendingSeekMs = -1;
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
        loadingOverlay = null;
        errorOverlay = null;
        wantPlayWhenReady = true;
        pendingSeekMs = -1;
        sourceCancelled.set(false);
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
        if ("video".equals(cur.kind) || "audio".equals(cur.kind)) showLoading("লোড হচ্ছে…");
        if ("photo".equals(cur.kind)) {
            // Big sharp preview first (<=1280px size), original replaces
            // it when the full download completes. Minithumbnail only as
            // an instant placeholder behind it.
            photoView = new ZoomImageView(this);
            photoView.swipeListener = dir -> swipePhoto(dir);
            if (cur.miniThumb != null) {
                Bitmap mini = BitmapFactory.decodeByteArray(
                        cur.miniThumb, 0, cur.miniThumb.length);
                if (mini != null) photoView.setImageBitmap(mini);
            }
            stage.addView(photoView, new FrameLayout.LayoutParams(-1, -1));
            loadPreviewImage();
        }
        if ("video".equals(cur.kind) || "audio".equals(cur.kind)) loadPreviewImage();
        if ("audio".equals(cur.kind)) showAudioCover();
        if ("video".equals(cur.kind)) setupSurface();
        startDownload();
    }

    /** Downloads the larger preview/poster file and shows it big:
     *  photo -> sharp preview until original arrives; video/audio ->
     *  poster/cover behind the loading overlay. */
    private void loadPreviewImage() {
        if (cur.previewFileId == 0 || cur.previewFileId == cur.fileId) return;
        final Entry forEntry = cur;
        TdClient.send(new TdApi.DownloadFile(cur.previewFileId, 24, 0, 0, false), r -> {
            if (!(r instanceof TdApi.File)) return;
            TdApi.File f = (TdApi.File) r;
            if (f.local == null || !f.local.isDownloadingCompleted
                    || f.local.path == null) return;
            new Thread(() -> {
                Bitmap bmp = decodeSampled(f.local.path, 1600);
                if (bmp == null) return;
                runOnUiThread(() -> {
                    if (cur != forEntry || downloadComplete) return;
                    if ("photo".equals(cur.kind) && photoView != null) {
                        photoView.setImageBitmap(bmp);
                    } else if (("video".equals(cur.kind) || "audio".equals(cur.kind))
                            && !playerPrepared) {
                        ImageView poster = new ImageView(this);
                        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        poster.setImageBitmap(bmp);
                        poster.setTag("poster");
                        stage.addView(poster, 0,
                                new FrameLayout.LayoutParams(-1, -1));
                    }
                });
            }).start();
        });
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
                if (player != null && surfaceView != null) player.setVideoSurfaceView(surfaceView);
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
            if (localPath != null) maybeStartPlayer();
            else if (cur.size > 0)
                showLoading("Buffering… " + (downloadedBytes * 100 / cur.size) + "%\n" + cur.name);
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
            if (!playerPrepared) showLoading("Buffering… " + (downloadedBytes * 100 / cur.size) + "%" + eta + "\n" + cur.name);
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

    // ---------- Streaming player (Media3 ExoPlayer + FFmpeg) ----------
    // Universal playback: ExoPlayer extractors cover mp4/mkv/webm/mov/
    // ts/m2ts/avi/flv/3gp/mpg containers; the NextLib FFmpeg extension
    // (GPL-3.0) software-decodes codecs the phone lacks (AC3/DTS/Opus,
    // HEVC/VP9/AV1 fallback). Tap = autoplay, no format picker.
    //
    // The old MediaPlayer opened the still-growing TDLib file directly:
    // its extractor hit EOF / missing moov and failed with
    // "not supported" for most online videos. Instead ExoPlayer reads
    // through GrowingFileDataSource, which knows the full size up front
    // and simply blocks (buffering) until TDLib has downloaded the
    // requested bytes — including moov-at-end and seek targets.
    private void maybeStartPlayer() {
        if (playerStarted || localPath == null) return;
        if ("video".equals(cur.kind) && !surfaceReady) return;
        playerStarted = true;
        sourceCancelled.set(false);
        try {
            NextRenderersFactory renderers = new NextRenderersFactory(this);
            renderers.setExtensionRendererMode(
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
            player = new ExoPlayer.Builder(this, renderers).build();
            if ("video".equals(cur.kind) && surfaceView != null)
                player.setVideoSurfaceView(surfaceView);
            player.setWakeMode(C.WAKE_MODE_NETWORK);
            DataSource.Factory factory = () -> new GrowingFileDataSource();
            DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true);
            ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(
                    factory, extractors)
                    .createMediaSource(new MediaItem.Builder()
                            .setUri("nestnix://stream/" + cur.fileId)
                            .setMimeType(mimeHint())
                            .build());
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) {
                        playerPrepared = true;
                        hideLoading();
                        hideError();
                        applySpeed();
                        if (pendingSeekMs > 0) {
                            player.seekTo(pendingSeekMs);
                            pendingSeekMs = -1;
                        } else {
                            int resume = getSharedPreferences("nestnix_secure", MODE_PRIVATE)
                                    .getInt(resumeKey(), 0);
                            if (resume > 3000 && player.getDuration() > resume + 5000) {
                                player.seekTo(resume);
                                setStatus("⏩ আগের জায়গা থেকে চলছে (" + fmtTime(resume) + ")");
                            }
                        }
                        playBtn.setText(player.isPlaying() ? "⏸" : "▶");
                        updateBufferUi();
                        handler.removeCallbacks(tick);
                        handler.post(tick);
                        if ("audio".equals(cur.kind)) showAudioNotification();
                    } else if (state == Player.STATE_BUFFERING) {
                        if (!playerPrepared)
                            showLoading("Buffering…"
                                    + (cur.size > 0 && !downloadComplete
                                       ? " " + (downloadedBytes * 100 / cur.size) + "%" : "")
                                    + "\n" + cur.name);
                        else setStatus("Buffering…");
                    } else if (state == Player.STATE_ENDED) {
                        playBtn.setText("▶");
                        seekBar.setProgress(1000);
                        cancelAudioNotification();
                        getSharedPreferences("nestnix_secure", MODE_PRIVATE).edit()
                                .remove(resumeKey()).apply();
                        if (index + 1 < playlist.size()) step(1);
                    }
                }
                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    playBtn.setText(isPlaying ? "⏸" : "▶");
                }
                @Override public void onVideoSizeChanged(VideoSize vs) {
                    fitSurface(vs.width, vs.height);
                }
                @Override public void onPlayerError(PlaybackException error) {
                    hideLoading();
                    long pos = player != null ? player.getCurrentPosition() : 0;
                    if (pos > 3000) pendingSeekMs = pos;
                    boolean codec = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                            || error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                            || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                            || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                            || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
                    showError(codec
                            ? "⚠️ এই file-এর codec এই ফোনে চালানো যাচ্ছে না।\nDownload করে অন্য player-এ চালাতে পারো।"
                            : "⚠️ Play করতে সমস্যা হলো (network/buffer)।\nআবার চেষ্টা করো, বা পুরোটা download করে চালাও।");
                    playBtn.setText("▶");
                }
            });
            player.setMediaSource(source);
            player.setPlayWhenReady(wantPlayWhenReady && !userPaused);
            player.prepare();
            showLoading("Buffering…\n" + cur.name);
            setStatus("Streaming শুরু হচ্ছে…");
        } catch (Exception e) {
            playerStarted = false;
            hideLoading();
            showError("⚠️ Play করা গেল না: " + e.getMessage());
        }
    }

    private String mimeHint() {
        String n = cur.name == null ? "" : cur.name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".ts") || n.endsWith(".m2ts") || n.endsWith(".mts")) return "video/mp2t";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".flv")) return "video/x-flv";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".mpg") || n.endsWith(".mpeg")) return "video/mpeg";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a") || n.endsWith(".aac")) return "audio/mp4";
        if (n.endsWith(".ogg") || n.endsWith(".opus")) return "audio/ogg";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".wav")) return "audio/wav";
        return "video".equals(cur.kind) ? "video/mp4" : "audio/mpeg";
    }

    /** Reads the TDLib file while it is still downloading: reports the
     *  full size, blocks until requested bytes exist (buffering), so
     *  extractors never see a truncated file. Seek = block until the
     *  download prefix reaches the target. */
    private class GrowingFileDataSource extends BaseDataSource {
        private RandomAccessFile raf;
        private long position;
        private long bytesRemaining;
        GrowingFileDataSource() { super(true); }
        @Override public long open(DataSpec dataSpec) throws IOException {
            transferInitializing(dataSpec);
            if (localPath == null) throw new IOException("no local path yet");
            raf = new RandomAccessFile(localPath, "r");
            position = dataSpec.position;
            long total = cur.size > 0 ? cur.size
                    : Math.max(raf.length(), downloadedBytes);
            bytesRemaining = dataSpec.length == C.LENGTH_UNSET
                    ? Math.max(0, total - position)
                    : Math.min(dataSpec.length, Math.max(0, total - position));
            transferStarted(dataSpec);
            return bytesRemaining;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
            long lastSeen = downloadedBytes;
            long lastProgressAt = System.currentTimeMillis();
            while (true) {
                if (sourceCancelled.get() || Thread.currentThread().isInterrupted())
                    throw new IOException("cancelled");
                long avail = downloadComplete
                        ? Math.max(cur.size, raf.length())
                        : downloadedBytes;
                if (position < avail) {
                    int toRead = (int) Math.min(Math.min(length, bytesRemaining),
                            avail - position);
                    raf.seek(position);
                    int n = raf.read(buffer, offset, toRead);
                    if (n > 0) {
                        position += n;
                        bytesRemaining -= n;
                        bytesTransferred(n);
                        return n;
                    }
                    if (downloadComplete) return C.RESULT_END_OF_INPUT;
                } else if (downloadComplete) {
                    return C.RESULT_END_OF_INPUT;
                }
                if (downloadedBytes != lastSeen) {
                    lastSeen = downloadedBytes;
                    lastProgressAt = System.currentTimeMillis();
                } else if (System.currentTimeMillis() - lastProgressAt > 60000) {
                    throw new IOException("download stalled");
                }
                try { Thread.sleep(120); }
                catch (InterruptedException e) { throw new IOException("cancelled"); }
            }
        }
        @Override public android.net.Uri getUri() {
            return android.net.Uri.parse("nestnix://stream/" + (cur == null ? 0 : cur.fileId));
        }
        @Override public void close() throws IOException {
            if (raf != null) { raf.close(); raf = null; }
            transferEnded();
        }
    }

    private void fitSurface(int vw, int vh) {
        if (surfaceView == null || vw <= 0 || vh <= 0) return;
        int sw = stage.getWidth(), sh = stage.getHeight();
        if (sw == 0 || sh == 0) { handler.postDelayed(() -> fitSurface(vw, vh), 100); return; }
        float scale = Math.min((float) sw / vw, (float) sh / vh);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                Math.max(1, (int) (vw * scale)), Math.max(1, (int) (vh * scale)));
        p.gravity = Gravity.CENTER;
        surfaceView.setLayoutParams(p);
    }

    // ---------- Loading / error overlays (never a blank screen) ----------
    private void showLoading(String text) {
        runOnUiThread(() -> {
            if (loadingOverlay == null) {
                loadingOverlay = new LinearLayout(this);
                loadingOverlay.setOrientation(LinearLayout.VERTICAL);
                loadingOverlay.setGravity(Gravity.CENTER);
                loadingOverlay.setPadding(dp(24), dp(24), dp(24), dp(24));
                ProgressBar bar = new ProgressBar(this);
                loadingOverlay.addView(bar);
                loadingText = new TextView(this);
                loadingText.setTextColor(FG);
                loadingText.setTextSize(15);
                loadingText.setGravity(Gravity.CENTER);
                loadingText.setPadding(0, dp(14), 0, 0);
                loadingOverlay.addView(loadingText);
                stage.addView(loadingOverlay, new FrameLayout.LayoutParams(-1, -1));
            }
            loadingText.setText(Tr.t(this, text));
            loadingOverlay.setVisibility(View.VISIBLE);
            loadingOverlay.bringToFront();
        });
    }
    private void hideLoading() {
        runOnUiThread(() -> {
            if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
        });
    }
    private void showError(String msg) {
        runOnUiThread(() -> {
            hideLoading();
            if (errorOverlay != null) stage.removeView(errorOverlay);
            errorOverlay = new LinearLayout(this);
            errorOverlay.setOrientation(LinearLayout.VERTICAL);
            errorOverlay.setGravity(Gravity.CENTER);
            errorOverlay.setPadding(dp(28), dp(24), dp(28), dp(24));
            TextView t = new TextView(this);
            t.setText(Tr.t(this, msg));
            t.setTextColor(FG);
            t.setTextSize(16);
            t.setGravity(Gravity.CENTER);
            errorOverlay.addView(t);
            errorOverlay.addView(overlayBtn("🔄 আবার চেষ্টা করো", v -> retryPlayer()));
            errorOverlay.addView(overlayBtn("⬇ পুরোটা download করে চালাও", v -> downloadThenPlay()));
            errorOverlay.addView(overlayBtn("↗ অন্য player-এ খোলো", v -> openExternal()));
            stage.addView(errorOverlay, new FrameLayout.LayoutParams(-1, -1));
            errorOverlay.bringToFront();
            setStatus("");
        });
    }
    private TextView overlayBtn(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(Tr.t(this, label));
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(20), dp(13), dp(20), dp(13));
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(dp(999));
        b.setBackground(bg);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(14), 0, 0);
        b.setLayoutParams(p);
        b.setOnClickListener(l);
        return b;
    }
    private void hideError() {
        runOnUiThread(() -> {
            if (errorOverlay != null) errorOverlay.setVisibility(View.GONE);
        });
    }
    private void retryPlayer() {
        hideError();
        releasePlayerOnly();
        playerStarted = false;
        playerPrepared = false;
        userPaused = false;
        startDownload();
        maybeStartPlayer();
    }
    private void downloadThenPlay() {
        hideError();
        if (downloadComplete) { retryPlayer(); return; }
        showLoading("Download হচ্ছে… "
                + (cur.size > 0 ? (downloadedBytes * 100 / cur.size) + "%" : "")
                + "\n" + cur.name);
        setStatus("⬇ পুরোটা download হচ্ছে, শেষ হলেই চলবে");
        startDownload();
        handler.post(new Runnable() {
            @Override public void run() {
                if (downloadComplete) { retryPlayer(); return; }
                showLoading("Download হচ্ছে… "
                        + (cur.size > 0 ? (downloadedBytes * 100 / cur.size) + "%" : "")
                        + "\n" + cur.name);
                handler.postDelayed(this, 700);
            }
        });
    }
    private void openExternal() {
        if (!downloadComplete || localPath == null) {
            Toast.makeText(this, Tr.t(this,
                    "আগে পুরোটা download হতে দাও, তারপর অন্য player-এ খুলবে"),
                    Toast.LENGTH_LONG).show();
            downloadThenPlay();
            return;
        }
        new Thread(() -> {
            try {
                File dir = new File(getCacheDir(), "share");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                String safe = cur.name == null ? "file"
                        : cur.name.replaceAll("[^A-Za-z0-9._-]", "_");
                File dest = new File(dir, safe);
                try (InputStream in = new FileInputStream(localPath);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                android.net.Uri uri = android.net.Uri.parse(
                        "content://com.eshan.nestnix.share/" + safe);
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, mimeHint());
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    try { startActivity(i); }
                    catch (Exception e) {
                        Toast.makeText(this, Tr.t(this,
                                "ফোনে অন্য player পাওয়া গেল না"),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this,
                        "খোলা গেল না: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null && playerPrepared) {
                try {
                    long dur = player.getDuration();
                    long pos = player.getCurrentPosition();
                    if (dur > 0) {
                        seekBar.setProgress((int) (pos * 1000 / dur));
                        long buffered = player.getBufferedPosition();
                        int dl = cur.size > 0
                                ? (int) Math.min(1000, downloadedBytes * 1000 / cur.size) : 0;
                        seekBar.setSecondaryProgress(Math.max(dl,
                                (int) Math.min(1000, buffered * 1000 / dur)));
                        timeView.setText(fmtTime((int) pos) + " / " + fmtTime((int) dur));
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
            wantPlayWhenReady = true;
            if (player != null) player.setPlayWhenReady(true);
            else maybeStartPlayer();
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            userPaused = true;
            playBtn.setText("▶");
        } else {
            player.play();
            userPaused = false;
            playBtn.setText("⏸");
            handler.post(tick);
        }
    }

    private void seekToFraction(float frac) {
        if (player == null || !playerPrepared) return;
        long dur = player.getDuration();
        if (dur <= 0) return;
        // Any position is allowed: the DataSource buffers until TDLib
        // has downloaded that part. Boost download priority on seek.
        if (!downloadComplete && cur.fileId != 0)
            TdClient.send(new TdApi.DownloadFile(cur.fileId, 32, 0, 0, false), r -> {});
        player.seekTo((long) (frac * dur));
        if (!downloadComplete) setStatus("Buffering…");
    }

    private void applySpeed() {
        if (player != null) {
            try { player.setPlaybackSpeed(speed); } catch (Exception ignored) {}
        }
    }

    private void releasePlayerOnly() {
        handler.removeCallbacks(tick);
        sourceCancelled.set(true);
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        sourceCancelled.set(false);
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
