package com.eshan.nestnix;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Typeface;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;

/**
 * App lock: PIN pad on launch. A wrong PIN quietly opens a working
 * decoy calculator (and, if enabled, snaps a front-camera photo into
 * app-private storage). Fingerprint unlock optional (API 28+).
 * Only a salted SHA-256 hash of the PIN is stored.
 */
public class LockActivity extends Activity {
    public static boolean unlockedThisProcess = false;

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("nestnix_secure", Context.MODE_PRIVATE);
    }
    public static boolean lockOn(Context c) { return prefs(c).getBoolean("applock_on", false); }
    public static boolean pinSet(Context c) { return prefs(c).getString("applock_hash", null) != null; }
    public static String hash(String salt, String pin) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest((salt + ":" + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }
    public static void setPin(Context c, String pin) {
        byte[] s = new byte[16]; new SecureRandom().nextBytes(s);
        StringBuilder salt = new StringBuilder();
        for (byte x : s) salt.append(String.format(Locale.US, "%02x", x));
        prefs(c).edit().putString("applock_hash", salt + ":" + hash(salt.toString(), pin))
                .putInt("applock_len", pin.length())
                .putBoolean("applock_on", true).apply();
    }
    public static boolean matches(Context c, String pin) {
        String saved = prefs(c).getString("applock_hash", null);
        if (saved == null) return false;
        int sep = saved.indexOf(':');
        if (sep < 0) return false;
        return MessageDigest.isEqual(
                saved.substring(sep + 1).getBytes(StandardCharsets.UTF_8),
                hash(saved.substring(0, sep), pin).getBytes(StandardCharsets.UTF_8));
    }
    public static File wrongDir(Context c) {
        File d = new File(c.getFilesDir(), "wrongpin");
        d.mkdirs();
        return d;
    }
    public static int wrongCount(Context c) {
        File[] f = wrongDir(c).listFiles();
        return f == null ? 0 : f.length;
    }

    /** Front-camera still into app-private storage; silent on failure. */
    public static void capturePhoto(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) return;
        final Context app = ctx.getApplicationContext();
        HandlerThread th = new HandlerThread("nestnix-cam");
        th.start();
        Handler h = new Handler(th.getLooper());
        try {
            CameraManager cm = (CameraManager) app.getSystemService(CAMERA_SERVICE);
            String front = null;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    front = id; break;
                }
            }
            if (front == null && cm.getCameraIdList().length > 0)
                front = cm.getCameraIdList()[0];
            if (front == null) { th.quitSafely(); return; }
            ImageReader reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 1);
            reader.setOnImageAvailableListener(r -> {
                try (Image img = r.acquireLatestImage()) {
                    if (img == null) return;
                    ByteBuffer buf = img.getPlanes()[0].getBuffer();
                    byte[] bytes = new byte[buf.remaining()];
                    buf.get(bytes);
                    File out = new File(wrongDir(app),
                            "wrong_" + System.currentTimeMillis() + ".jpg");
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(bytes);
                    }
                } catch (Exception ignored) {}
                th.quitSafely();
            }, h);
            cm.openCamera(front, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice cam) {
                    try {
                        cam.createCaptureSession(
                                Collections.singletonList(reader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession s) {
                                        try {
                                            CaptureRequest.Builder b = cam.createCaptureRequest(
                                                    CameraDevice.TEMPLATE_STILL_CAPTURE);
                                            b.addTarget(reader.getSurface());
                                            s.capture(b.build(), null, h);
                                        } catch (Exception e) { cam.close(); th.quitSafely(); }
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession s) {
                                        cam.close(); th.quitSafely();
                                    }
                                }, h);
                    } catch (Exception e) { cam.close(); th.quitSafely(); }
                }
                @Override public void onDisconnected(CameraDevice cam) { cam.close(); th.quitSafely(); }
                @Override public void onError(CameraDevice cam, int e) { cam.close(); th.quitSafely(); }
            }, h);
        } catch (Exception e) { th.quitSafely(); }
    }

    private String entered = "";
    private TextView dots;
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        showPinPad();
        if (prefs(this).getBoolean("applock_fingerprint", false)) tryFingerprint();
    }
    @Override public void onBackPressed() { moveTaskToBack(true); }

    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(Tr.t(this, s)); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        return t;
    }
    private void showPinPad() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#0B1220"));
        root.setPadding(dp(32), dp(32), dp(32), dp(32));
        root.addView(tv("🪺", 56, Color.WHITE, true));
        root.addView(tv("Nestnix", 30, Color.WHITE, true));
        root.addView(tv("PIN দাও", 15, Color.parseColor("#9AA7B8"), false));
        dots = tv("", 34, Color.WHITE, true);
        dots.setPadding(0, dp(18), 0, dp(18));
        root.addView(dots);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        String[] keys = {"1","2","3","4","5","6","7","8","9","✓","0","⌫"};
        for (String k : keys) {
            TextView key = tv(k, 28, Color.WHITE, true);
            key.setPadding(dp(30), dp(16), dp(30), dp(16));
            key.setOnClickListener(v -> onKey(k));
            grid.addView(key);
        }
        root.addView(grid);
        if (prefs(this).getBoolean("applock_fingerprint", false)) {
            TextView fp = tv("👆 Fingerprint দিয়ে খোলো", 16,
                    Color.parseColor("#1593E6"), true);
            fp.setPadding(0, dp(22), 0, 0);
            fp.setOnClickListener(v -> tryFingerprint());
            root.addView(fp);
        }
        setContentView(root);
        updateDots();
    }
    private void updateDots() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < entered.length(); i++) sb.append("● ");
        dots.setText(sb.length() == 0 ? "○ ○ ○ ○" : sb.toString().trim());
    }
    private int wrongCheckToken = 0;
    private void onKey(String k) {
        if ("✓".equals(k)) {
            if (matches(this, entered)) unlock(); else wrongPin();
            return;
        }
        if ("⌫".equals(k)) {
            wrongCheckToken++;
            if (!entered.isEmpty()) entered = entered.substring(0, entered.length() - 1);
            updateDots();
            return;
        }
        if (entered.length() < 6) entered += k;
        updateDots();
        int pinLen = prefs(this).getInt("applock_len", 0);
        if (entered.length() >= 4 && matches(this, entered)) {
            // Remember length for legacy PINs so wrong PINs fail fast.
            prefs(this).edit().putInt("applock_len", entered.length()).apply();
            unlock();
        } else if (pinLen > 0 && entered.length() >= pinLen) {
            // Known PIN length (e.g. 4): wrong PIN opens calculator at once.
            wrongPin();
        } else if (entered.length() == 6) {
            wrongPin();
        } else if (pinLen == 0 && entered.length() == 4) {
            // Legacy PIN of unknown length: brief grace for 5th/6th digit,
            // then a 4-digit wrong PIN opens the calculator.
            final int token = ++wrongCheckToken;
            final String snapshot = entered;
            new android.os.Handler(getMainLooper()).postDelayed(() -> {
                if (token == wrongCheckToken && snapshot.equals(entered)
                        && !matches(this, entered)) wrongPin();
            }, 900);
        }
    }
    private void wrongPin() {
        if (prefs(this).getBoolean("applock_photo", false)) capturePhoto(this);
        entered = "";
        showCalculator();
    }
    private void unlock() {
        unlockedThisProcess = true;
        setResult(RESULT_OK);
        finish();
    }
    private void tryFingerprint() {
        if (Build.VERSION.SDK_INT < 28) {
            Toast.makeText(this, "এই ফোনে fingerprint unlock চলবে না", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                    .setTitle("Nestnix unlock")
                    .setSubtitle("Fingerprint দাও")
                    .setNegativeButton("PIN", getMainExecutor(), (d, w) -> {})
                    .build();
            prompt.authenticate(new CancellationSignal(), getMainExecutor(),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(
                                BiometricPrompt.AuthenticationResult r) { unlock(); }
                    });
        } catch (Exception e) {
            Toast.makeText(this, "Fingerprint পাওয়া যায়নি — PIN দাও", Toast.LENGTH_LONG).show();
        }
    }

    // ---------- Decoy calculator ----------
    private String calcDisplay = "0";
    private double calcAcc = Double.NaN;
    private String calcOp = "";
    private boolean calcFresh = true;
    private TextView calcView;
    private void showCalculator() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111111"));
        root.setPadding(dp(20), dp(40), dp(20), dp(20));
        calcView = tv("0", 56, Color.WHITE, true);
        calcView.setGravity(Gravity.END);
        calcView.setPadding(dp(8), dp(30), dp(8), dp(30));
        root.addView(calcView);
        String[][] rows = {
                {"C", "±", "%", "÷"},
                {"7", "8", "9", "×"},
                {"4", "5", "6", "−"},
                {"1", "2", "3", "+"},
                {"0", ".", "⌫", "="}};
        for (String[] row : rows) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (String k : row) {
                TextView key = tv(k, 26, Color.WHITE, true);
                key.setPadding(0, dp(20), 0, dp(20));
                key.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                key.setOnClickListener(v -> calcKey(k));
                r.addView(key);
            }
            root.addView(r);
        }
        setContentView(root);
    }
    private void calcKey(String k) {
        try {
            switch (k) {
                case "C": calcDisplay = "0"; calcAcc = Double.NaN; calcOp = ""; calcFresh = true; break;
                case "⌫":
                    calcDisplay = calcDisplay.length() > 1
                            ? calcDisplay.substring(0, calcDisplay.length() - 1) : "0";
                    break;
                case "±": calcDisplay = fmt(-Double.parseDouble(calcDisplay)); break;
                case "%": calcDisplay = fmt(Double.parseDouble(calcDisplay) / 100); break;
                case "+": case "−": case "×": case "÷":
                    applyOp();
                    calcOp = k; calcFresh = true;
                    break;
                case "=":
                    applyOp();
                    calcOp = ""; calcFresh = true;
                    break;
                default:
                    if (calcFresh || "0".equals(calcDisplay)) {
                        calcDisplay = ".".equals(k) ? "0." : k;
                        calcFresh = false;
                    } else if (!(".".equals(k) && calcDisplay.contains("."))) {
                        calcDisplay += k;
                    }
            }
        } catch (Exception e) { calcDisplay = "Error"; calcFresh = true; }
        calcView.setText(calcDisplay);
    }
    private void applyOp() {
        double cur = Double.parseDouble(calcDisplay);
        if (Double.isNaN(calcAcc) || calcOp.isEmpty()) { calcAcc = cur; return; }
        switch (calcOp) {
            case "+": calcAcc += cur; break;
            case "−": calcAcc -= cur; break;
            case "×": calcAcc *= cur; break;
            case "÷": calcAcc = cur == 0 ? Double.NaN : calcAcc / cur; break;
        }
        calcDisplay = Double.isNaN(calcAcc) ? "Error" : fmt(calcAcc);
    }
    private String fmt(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15)
            return String.valueOf((long) d);
        return String.format(Locale.US, "%.8f", d).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
