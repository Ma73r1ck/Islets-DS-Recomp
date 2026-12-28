package gmport.steam;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import com.yoyogames.runner.RunnerJNILib;
import java.io.File;

/**
 * Buttons drawn over the game, for a phone. To the engine they are one more gamepad, the same kind as the
 * AYN Thor's, so the game's own prompts name these very letters (Nintendo's or Xbox's). Disappears when a real gamepad is used
 * and comes back at a touch.
 */
@SuppressLint("ViewConstructor")
public final class ScreenPad extends View {
    private static final int ID = 0x5744;                        // no real device has a number this high
    private static final int CREAM = 0xFFE3B5, FIRE = 0xFFB45A;
    private static boolean wanted, added;
    private static ScreenPad shown;

    static File flag(android.content.Context c) { return new File(c.getFilesDir(), "pad.on"); }

    /** Xbox letters if this file exists, else Nintendo ones; the game reads it too (gm_input32.cpp). */
    static File xbox(android.content.Context c) { return new File(c.getFilesDir(), "xbox.on"); }

    /** Until the user chooses: Nintendo on an AYN device, where the letters are printed that way, Xbox elsewhere. */
    static void firstTime(android.content.Context c) {
        if (L.prefs(c).contains("letters")) return;
        try { if (!"AYN".equalsIgnoreCase(android.os.Build.MANUFACTURER)) xbox(c).createNewFile(); }
        catch (java.io.IOException e) { Journal.add("xbox.on: " + e); }
        L.prefs(c).edit().putString("letters", "set").apply();
    }

    /** After every setContentView of the game's screen. */
    public static void attach(Activity a) {
        shown = null;
        wanted = flag(a).exists();
        if (!wanted) return;
        shown = new ScreenPad(a);
        a.addContentView(shown, new ViewGroup.LayoutParams(-1, -1));
    }

    /** From the engine's own search for gamepads, after the real ones. */
    public static void poll() {
        if (!wanted || added) return;
        added = true;
        // The mask lists A B X Y, back, start, both sticks' buttons, L, R, the d-pad and both triggers, as Gamepad.java does.
        RunnerJNILib.onGPDeviceAdded(ID, "Xbox Wireless Controller", "islets screen pad", 0x028E, 0x045E, 4, 1, 0x1FFDF | gmport.Pads.GUIDE);
        android.util.Log.i("yoyo", "GAMEPAD :: on the screen");
    }

    public static void real() {
        ScreenPad p = shown;
        if (p != null && p.visible) { p.release(); p.visible = false; p.invalidate(); }
    }

    private static final class Key {
        final String name; final int code; float x, y, w, h; int finger = -1;
        Key(String n, int c) { name = n; code = c; }
        boolean round() { return w == h; }
    }
    private Key[] keys = {
        new Key("B", KeyEvent.KEYCODE_BUTTON_B), new Key("A", KeyEvent.KEYCODE_BUTTON_A),
        new Key("Y", KeyEvent.KEYCODE_BUTTON_Y), new Key("X", KeyEvent.KEYCODE_BUTTON_X),
        new Key("L", KeyEvent.KEYCODE_BUTTON_L1), new Key("ZL", KeyEvent.KEYCODE_BUTTON_L2),
        new Key("R", KeyEvent.KEYCODE_BUTTON_R1), new Key("ZR", KeyEvent.KEYCODE_BUTTON_R2),
        new Key("\u2212", KeyEvent.KEYCODE_BUTTON_SELECT), new Key("+", KeyEvent.KEYCODE_BUTTON_START)};
    private static final class Stick { float x, y, r, dx, dy; int finger = -1; final int axis; Stick(int a) { axis = a; } }
    private final Stick[] sticks = {new Stick(0), new Stick(2)};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private boolean visible = true;

    private ScreenPad(Activity a) {
        super(a);
        if (xbox(a).exists()) keys = new Key[] {
            new Key("A", KeyEvent.KEYCODE_BUTTON_A), new Key("B", KeyEvent.KEYCODE_BUTTON_B),
            new Key("X", KeyEvent.KEYCODE_BUTTON_X), new Key("Y", KeyEvent.KEYCODE_BUTTON_Y),
            new Key("LB", KeyEvent.KEYCODE_BUTTON_L1), new Key("LT", KeyEvent.KEYCODE_BUTTON_L2),
            new Key("RB", KeyEvent.KEYCODE_BUTTON_R1), new Key("RT", KeyEvent.KEYCODE_BUTTON_R2),
            new Key("\u29C9", KeyEvent.KEYCODE_BUTTON_SELECT), new Key("\u2261", KeyEvent.KEYCODE_BUTTON_START)};
        setFocusable(false);
        p.setTypeface(Typeface.SERIF);
        p.setTextAlign(Paint.Align.CENTER);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { place(); }
    @Override public android.view.WindowInsets onApplyWindowInsets(android.view.WindowInsets i) { place(); return super.onApplyWindowInsets(i); }

    private void place() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float left = 0, right = 0;
        android.view.WindowInsets in = getRootWindowInsets();
        android.view.DisplayCutout cut = android.os.Build.VERSION.SDK_INT >= 28 && in != null ? in.getDisplayCutout() : null;
        if (cut != null) { left = cut.getSafeInsetLeft(); right = cut.getSafeInsetRight(); }
        // A share of the height, but never smaller than a finger needs nor huge on a tablet.
        float mm = getResources().getDisplayMetrics().ydpi / 25.4f;
        if (mm < 4 || mm > 40) mm = getResources().getDisplayMetrics().densityDpi / 25.4f;
        float r = Math.max(4.2f * mm, Math.min(0.068f * h, 6.5f * mm)), gap = r * 0.35f, edge = r * 0.9f;
        float cx = w - right - edge - 3 * r - gap, cy = h - edge - 3 * r - gap, s = 2 * r + gap;
        put(0, cx, cy + s * 0.92f, 2 * r, 2 * r); put(1, cx + s * 0.92f, cy, 2 * r, 2 * r);
        put(2, cx - s * 0.92f, cy, 2 * r, 2 * r); put(3, cx, cy - s * 0.92f, 2 * r, 2 * r);
        float kw = 2.6f * r, kh = 1.4f * r, top = cy - s * 0.92f - r - gap * 1.6f - kh / 2;
        put(6, w - right - edge - kw / 2, top, kw, kh);
        put(7, w - right - edge - kw / 2, top - kh - gap, kw, kh);
        put(4, left + edge + kw / 2, top, kw, kh);
        put(5, left + edge + kw / 2, top - kh - gap, kw, kh);
        put(8, w / 2f - r * 1.3f, h - edge * 0.6f - r * 0.5f, 1.6f * r, r);
        put(9, w / 2f + r * 1.3f, h - edge * 0.6f - r * 0.5f, 1.6f * r, r);
        Stick a = sticks[0], b = sticks[1];
        a.r = 2.1f * r; a.x = left + edge + a.r; a.y = h - edge - a.r;
        b.r = 1.45f * r; b.x = cx - s * 0.92f - r - gap * 2 - b.r; b.y = h - edge - b.r;
        invalidate();
    }
    private void put(int i, float x, float y, float w, float h) { Key k = keys[i]; k.x = x; k.y = y; k.w = w; k.h = h; }

    @Override protected void onDraw(Canvas c) {
        if (!visible) return;
        float line = Math.max(2, keys[0].w / 34);
        for (Key k : keys) {
            boolean on = k.finger >= 0;
            box.set(k.x - k.w / 2, k.y - k.h / 2, k.x + k.w / 2, k.y + k.h / 2);
            float round = k.round() ? k.w / 2 : k.h / 3;
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? 0x99000000 | FIRE : 0x47060C0E);
            c.drawRoundRect(box, round, round, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(line);
            p.setColor((on ? 0xFF000000 : 0x80000000) | CREAM);
            c.drawRoundRect(box, round, round, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor((on ? 0xFF000000 : 0xB3000000) | CREAM);
            p.setTextSize(k.round() ? k.h * 0.46f : k.h * 0.58f);
            c.drawText(k.name, k.x, k.y - (p.ascent() + p.descent()) / 2, p);
        }
        for (Stick s : sticks) {
            boolean on = s.finger >= 0;
            p.setStyle(Paint.Style.FILL); p.setColor(0x38060C0E); c.drawCircle(s.x, s.y, s.r, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(line); p.setColor(0x73000000 | CREAM); c.drawCircle(s.x, s.y, s.r, p);
            float x = s.x + s.dx * s.r * 0.62f, y = s.y + s.dy * s.r * 0.62f;
            p.setStyle(Paint.Style.FILL); p.setColor(on ? 0x99000000 | FIRE : 0x40000000 | CREAM); c.drawCircle(x, y, s.r * 0.42f, p);
            p.setStyle(Paint.Style.STROKE); p.setColor((on ? 0xFF000000 : 0x99000000) | CREAM); c.drawCircle(x, y, s.r * 0.42f, p);
        }
    }

    /** Takes every touch: one that reached the game would count as a mouse and switch its prompts to the keyboard. */
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), i = e.getActionIndex();
        if (a == MotionEvent.ACTION_DOWN && !visible) { visible = true; invalidate(); return true; }
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) down(e.getPointerId(i), e.getX(i), e.getY(i));
        else if (a == MotionEvent.ACTION_MOVE) for (int n = 0; n < e.getPointerCount(); n++) move(e.getPointerId(n), e.getX(n), e.getY(n));
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) up(e.getPointerId(i));
        else if (a == MotionEvent.ACTION_CANCEL) release();
        invalidate();
        return true;
    }

    private Key at(float x, float y) {
        Key best = null;
        float far = 1.3f;                                        // a little outside the edge still counts
        for (Key k : keys) {
            float dx = Math.abs(x - k.x) / (k.w / 2), dy = Math.abs(y - k.y) / (k.h / 2), d = k.round() ? (float) Math.hypot(dx, dy) : Math.max(dx, dy);
            if (d < far) { far = d; best = k; }
        }
        return best;
    }

    private void down(int id, float x, float y) {
        Key k = at(x, y);
        if (k != null) { if (k.finger < 0) press(k, id); return; }
        for (Stick s : sticks) if (s.finger < 0 && Math.hypot(x - s.x, y - s.y) < s.r * 1.35f) { s.finger = id; tilt(s, x, y); return; }
    }

    private void move(int id, float x, float y) {
        for (Stick s : sticks) if (s.finger == id) { tilt(s, x, y); return; }
        for (Key k : keys) if (k.finger == id) {                 // a thumb rolls from one button to the next
            Key n = at(x, y);
            if (n != null && n != k && n.finger < 0 && n.round() && k.round()) { lift(k); press(n, id); }
            return;
        }
    }

    private void up(int id) {
        for (Stick s : sticks) if (s.finger == id) centre(s);
        for (Key k : keys) if (k.finger == id) lift(k);
    }

    private void release() {
        for (Stick s : sticks) if (s.finger >= 0) centre(s);
        for (Key k : keys) if (k.finger >= 0) lift(k);
    }

    @Override public void onWindowFocusChanged(boolean on) { super.onWindowFocusChanged(on); if (!on) release(); }

    private void press(Key k, int id) { k.finger = id; performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); if (added) gmport.Pads.button(ID, k.code, true); }
    private void lift(Key k) { k.finger = -1; if (added) gmport.Pads.button(ID, k.code, false); }
    private void tilt(Stick s, float x, float y) {
        float dx = (x - s.x) / (s.r * 0.8f), dy = (y - s.y) / (s.r * 0.8f), d = (float) Math.hypot(dx, dy);
        if (d > 1) { dx /= d; dy /= d; }
        s.dx = dx; s.dy = dy;
        send(s);
    }
    private void centre(Stick s) { s.finger = -1; s.dx = s.dy = 0; send(s); }
    private void send(Stick s) { if (!added) return; RunnerJNILib.onGPNativeAxis(ID, s.axis, s.dx); RunnerJNILib.onGPNativeAxis(ID, s.axis + 1, s.dy); }
}
