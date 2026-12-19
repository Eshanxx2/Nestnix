package com.eshan.nestnix;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

/** Basic photo editor: rotate, crop square, filters. Saves a copy in
 *  app-private storage and returns its path; original untouched. */
public class EditorActivity extends Activity {
    private Bitmap bmp;
    private ImageView iv;
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String path = getIntent().getStringExtra("path");
        bmp = path == null ? null : BitmapFactory.decodeFile(path);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0B0F16"));
        TextView title = new TextView(this);
        title.setText("🎨 Photo editor");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setPadding(dp(16), dp(14), dp(16), dp(6));
        root.addView(title);
        iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
        if (bmp != null) iv.setImageBitmap(bmp);
        root.addView(iv);
        LinearLayout row1 = new LinearLayout(this);
        row1.addView(btn("⟳ Rotate", v -> rotate()));
        row1.addView(btn("⬜ Crop square", v -> cropSquare()));
        row1.addView(btn("↔ Flip", v -> flip()));
        root.addView(row1);
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(btn("⬛ B&W", v -> filter(gray())));
        row2.addView(btn("🟤 Sepia", v -> filter(sepia())));
        row2.addView(btn("☀ Bright", v -> filter(bright())));
        root.addView(row2);
        LinearLayout row3 = new LinearLayout(this);
        row3.addView(btn("✕ Cancel", v -> finish()));
        row3.addView(btn("💾 Save copy", v -> save()));
        root.addView(row3);
        setContentView(root);
        if (bmp == null) {
            Toast.makeText(this, Tr.t(this, "ছবি খোলা গেল না"), Toast.LENGTH_LONG).show();
            finish();
        }
    }
    private TextView btn(String s, android.view.View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(Tr.t(this, s)); t.setTextColor(Color.WHITE); t.setTextSize(16);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(16), dp(8), dp(16));
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        t.setOnClickListener(l);
        return t;
    }
    private void rotate() {
        Matrix m = new Matrix(); m.postRotate(90);
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        iv.setImageBitmap(bmp);
    }
    private void flip() {
        Matrix m = new Matrix(); m.postScale(-1, 1);
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        iv.setImageBitmap(bmp);
    }
    private void cropSquare() {
        int s = Math.min(bmp.getWidth(), bmp.getHeight());
        bmp = Bitmap.createBitmap(bmp, (bmp.getWidth() - s) / 2,
                (bmp.getHeight() - s) / 2, s, s);
        iv.setImageBitmap(bmp);
    }
    private ColorMatrix gray() { ColorMatrix m = new ColorMatrix(); m.setSaturation(0); return m; }
    private ColorMatrix sepia() {
        return new ColorMatrix(new float[]{
                .393f, .769f, .189f, 0, 0,
                .349f, .686f, .168f, 0, 0,
                .272f, .534f, .131f, 0, 0,
                0, 0, 0, 1, 0});
    }
    private ColorMatrix bright() {
        ColorMatrix m = new ColorMatrix();
        m.setScale(1.2f, 1.2f, 1.2f, 1f);
        return m;
    }
    private void filter(ColorMatrix cm) {
        Bitmap out = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), bmp.getConfig());
        Canvas c = new Canvas(out);
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(bmp, 0, 0, p);
        bmp = out;
        iv.setImageBitmap(bmp);
    }
    private void save() {
        try {
            File dir = new File(getFilesDir(), "edited");
            dir.mkdirs();
            File out = new File(dir, "edited_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            }
            Intent r = new Intent();
            r.putExtra("path", out.getAbsolutePath());
            setResult(RESULT_OK, r);
            finish();
        } catch (Exception e) {
            Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
