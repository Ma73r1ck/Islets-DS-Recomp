package gmport.steam;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import java.io.File;
import java.util.Locale;

/** One line at the top of the game: pictures a second, the usual and the longest wait for one, processor, battery. */
public final class Stats extends View {
    private static volatile boolean wanted;
    private static long last, sum, longest;                      // nanoseconds, under the class lock
    private static int count;

    static File flag(android.content.Context c) { return new File(c.getFilesDir(), "stats.on"); }

    public static void attach(Activity a) {
        wanted = flag(a).exists();
        if (!wanted) return;
        float d = a.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams((int) (330 * d), (int) (22 * d), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        p.topMargin = (int) (4 * d);
        a.addContentView(new Stats(a), p);
    }

    /** At the start of every picture, on the engine's thread. */
    public static void frame() {
        if (!wanted) return;
        long now = System.nanoTime();
        synchronized (Stats.class) {
            long t = now - last;
            if (last != 0 && t < 2_000_000_000L) { sum += t; count++; longest = Math.max(longest, t); }
            last = now;
        }
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Runnable tick = this::tick;
    private String text = "";
    private long cpu = -1, at;

    private Stats(Activity a) {
        super(a);
        p.setTypeface(Typeface.SERIF);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(12.5f * a.getResources().getDisplayMetrics().density);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); post(tick); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow(); }

    private void tick() {
        long s, l; int n;
        synchronized (Stats.class) { s = sum; l = longest; n = count; sum = longest = 0; count = 0; }
        long c = android.os.Process.getElapsedCpuTime(), now = SystemClock.elapsedRealtime();
        StringBuilder b = new StringBuilder();
        if (n > 0) b.append(String.format(Locale.ROOT, "%.0f FPS   %.1f / %.0f ", n * 1e9 / s, s / 1e6 / n, l / 1e6)).append("ms");
        else b.append("0 FPS");
        if (cpu >= 0 && now > at) b.append("   CPU ").append((c - cpu) * 100 / (now - at) / Runtime.getRuntime().availableProcessors()).append('%');
        cpu = c; at = now;
        Intent i = getContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i != null) {
            int full = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100), t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            b.append("   Battery ").append(i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, full)).append('%');
            if (t > 0) b.append(' ').append(Math.round(t / 10f)).append('\u00B0');
        }
        text = b.toString();
        invalidate();
        postDelayed(tick, 1000);
    }

    @Override protected void onDraw(Canvas c) {
        float w = p.measureText(text) / 2 + getHeight() * 0.5f, x = getWidth() / 2f;
        box.set(x - w, 0, x + w, getHeight());
        p.setColor(0x99060C0E);
        c.drawRoundRect(box, getHeight() / 3f, getHeight() / 3f, p);
        p.setColor(0xFFFFE3B5);
        c.drawText(text, x, getHeight() / 2f - (p.ascent() + p.descent()) / 2, p);
    }
}
