package gmport.steam;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/** The launcher's own pictures, drawn here from nothing: islands afloat in an evening sky. */
final class Look {
    private Look() {}

    /** An island: grass on top, rock hanging below. `w` is half its width; uneven, always the same way. */
    private static void island(Canvas c, Paint p, float x, float y, float w, int seed, int grass, int rock, int deep) {
        java.util.Random r = new java.util.Random(seed);
        int n = 9;
        Path s = new Path();
        s.moveTo(x - w, y);
        for (int i = 1; i < n; i++) {                            // from left to right along the underside
            float t = i / (float) n, d = (float) Math.pow(Math.sin(Math.PI * t), 1.4) * w * (0.75f + r.nextFloat() * 0.35f);
            s.lineTo(x - w + 2 * w * t, y + d);
        }
        s.lineTo(x + w, y);
        s.close();
        p.setStyle(Paint.Style.FILL);
        p.setPathEffect(new android.graphics.CornerPathEffect(w * 0.06f));
        p.setShader(new LinearGradient(0, y, 0, y + w, rock, deep, Shader.TileMode.CLAMP));
        c.drawPath(s, p);
        Path g = new Path();
        g.moveTo(x - w * 1.04f, y + w * 0.05f);
        g.quadTo(x - w * 0.5f, y - w * 0.24f, x, y - w * 0.13f);
        g.quadTo(x + w * 0.55f, y - w * 0.26f, x + w * 1.04f, y + w * 0.05f);
        for (int i = 6; i >= 0; i--) g.lineTo(x - w + 2 * w * (i + 0.5f) / 7, y + w * (0.07f + (i % 2) * 0.08f));
        g.close();
        p.setShader(new LinearGradient(0, y - w * 0.25f, 0, y + w * 0.15f, grass, rock, Shader.TileMode.CLAMP));
        c.drawPath(g, p);
        p.setPathEffect(null);
        p.setShader(null);
    }

    private static void cloud(Canvas c, Paint p, float x, float y, float w, int colour, int seed) {
        java.util.Random r = new java.util.Random(seed);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 9; i++) {
            float t = i / 8f - 0.5f, q = w * (0.12f + 0.13f * (1 - Math.abs(t) * 2)) * (0.8f + r.nextFloat() * 0.5f), a = x + t * w * 1.6f, b = y - q * 0.3f * r.nextFloat();
            p.setShader(new RadialGradient(a, b, q * 1.5f, colour, colour & 0xFFFFFF, Shader.TileMode.CLAMP));
            c.drawCircle(a, b, q * 1.5f, p);
        }
        p.setShader(null);
    }

    /** The whole screen, dark enough behind the words. */
    static final class Sky extends View {
        private android.graphics.Bitmap done;
        Sky(Context c) { super(c); }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            if (w <= 0 || h <= 0) return;
            done = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(done);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, h, new int[] {0xFF0B1730, 0xFF1C3350, 0xFF5A4658, 0xFFA5623F}, new float[] {0, 0.5f, 0.85f, 1}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            java.util.Random r = new java.util.Random(5);
            for (int i = 0; i < 70; i++) {
                float y = r.nextFloat() * h * 0.6f;
                p.setColor((int) (190 * (1 - y / h / 0.6f)) << 24 | 0xFFF3DC);
                c.drawCircle(r.nextFloat() * w, y, h * 0.0011f * (1 + r.nextFloat() * 1.5f), p);
            }
            float u = Math.min(w, h * 1.8f);
            cloud(c, p, w * 0.12f, h * 0.60f, u * 0.30f, 0x229FB6D0, 1);
            cloud(c, p, w * 0.88f, h * 0.42f, u * 0.26f, 0x1F9FB6D0, 2);
            island(c, p, w * 0.93f, h * 0.30f, u * 0.045f, 3, 0xFF4E6B5C, 0xFF3A4658, 0xFF26344A);
            island(c, p, w * 0.06f, h * 0.36f, u * 0.055f, 4, 0xFF4E6B5C, 0xFF3A4658, 0xFF26344A);
            island(c, p, w * 0.08f, h * 0.83f, u * 0.13f, 7, 0xFF7E9A5A, 0xFF4A3F4C, 0xFF241F2E);
            island(c, p, w * 0.92f, h * 0.79f, u * 0.15f, 8, 0xFF7E9A5A, 0xFF4A3F4C, 0xFF241F2E);
            cloud(c, p, w * 0.25f, h * 1.00f, u * 0.42f, 0x40F3C9A0, 5);
            cloud(c, p, w * 0.75f, h * 1.02f, u * 0.46f, 0x40F3C9A0, 6);
            p.setColor(0x66040810);
            c.drawRect(0, 0, w, h, p);
        }

        @Override protected void onDraw(Canvas c) { if (done != null) c.drawBitmap(done, 0, 0, null); }
    }

    /** The mark and the name. */
    static final class Name extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Name(Context c) { super(c); setContentDescription("Islets Recomp"); setLayerType(LAYER_TYPE_SOFTWARE, null); }

        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), r = h * 0.36f, big = h * 0.40f;
            p.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            p.setTextSize(big);
            p.setLetterSpacing(0.02f);
            float a = p.measureText("Islets "), gap = h * 0.16f;
            p.setTypeface(Typeface.SERIF);
            float b = p.measureText("Recomp") + h * 0.08f, k = Math.min(1, getWidth() / (2 * r + gap + a + b));
            c.translate((getWidth() - k * (2 * r + gap + a + b)) / 2, h * (1 - k) / 2);
            c.scale(k, k);
            island(c, p, r, h * 0.38f, r * 0.94f, 8, 0xFF9CBC6A, 0xFF7A5B4E, 0xFF3A2C38);
            float x = 2 * r + gap, y = h / 2 - (p.ascent() + p.descent()) / 2;
            p.setColor(0x99FF9A3C);
            p.setMaskFilter(new BlurMaskFilter(h * 0.07f, BlurMaskFilter.Blur.NORMAL));
            words(c, x, y, a);
            p.setMaskFilter(null);
            p.setShader(new LinearGradient(0, y - big * 0.75f, 0, y, 0xFFFFF3DC, 0xFFFFB968, Shader.TileMode.CLAMP));
            p.setColor(0xFFFFFFFF);
            words(c, x, y, a);
            p.setShader(null);
        }

        private void words(Canvas c, float x, float y, float a) {
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
            c.drawText("Islets ", x, y, p);
            p.setTypeface(Typeface.SERIF);
            c.drawText("Recomp", x + a, y, p);
        }
    }
}
