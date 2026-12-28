package gmport;

import android.app.Activity;
import android.app.Presentation;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import java.io.File;

/** A bare surface on the second screen; gm_bottom32.cpp draws the map into it on the game's own thread. */
public final class BottomScreen extends Presentation implements SurfaceHolder.Callback {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static BottomScreen shown;
    private static Activity wanted;
    private static int tries;
    private static final Runnable again = BottomScreen::open;

    private static native void nativeSurface(Surface s);
    private static native void nativeTouch(int action, int id, float x, float y);

    /** The launcher's setting: no map while this file exists. */
    public static File off(android.content.Context c) { return new File(c.getFilesDir(), "bottom.off"); }

    private BottomScreen(Activity a, Display d) { super(a, d); }

    static void on(Activity a) {
        if (off(a).exists()) return;
        wanted = a;
        tries = 0;
        open();
    }

    static void hideAll() {
        wanted = null;
        main.removeCallbacks(again);
        BottomScreen s = shown;
        shown = null;
        if (s == null) return;
        s.setOnDismissListener(null);
        try { s.dismiss(); } catch (RuntimeException e) { Log.w("yoyo", "second screen", e); }
    }

    /** Android allows one such window on a screen, and the launcher's may still be leaving, so this is tried for a while. The game runs without it too. */
    private static void open() {
        Activity a = wanted;
        if (a == null || shown != null || a.isFinishing()) return;
        try {
            int own = a.getDisplay().getDisplayId();
            for (Display d : a.getSystemService(DisplayManager.class).getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
                if (d.getDisplayId() == own) continue;
                BottomScreen s = new BottomScreen(a, d);
                s.show();
                s.setOnDismissListener(x -> { if (shown == s) shown = null; });      // the screen has gone
                shown = s;
                return;
            }
        } catch (RuntimeException e) {
            if (++tries < 40) main.postDelayed(again, 250);
            else Log.w("yoyo", "second screen", e);
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // the buttons stay with the game's own window
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
        setCancelable(false);
        SurfaceView v = new SurfaceView(getContext());
        v.getHolder().setFormat(PixelFormat.RGBA_8888);
        v.getHolder().addCallback(this);
        setContentView(v);
        getWindow().setLayout(-1, -1);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.systemBars());
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), i = e.getActionIndex();
        switch (a) {
            case MotionEvent.ACTION_MOVE: for (int k = 0; k < e.getPointerCount(); k++) nativeTouch(1, e.getPointerId(k), e.getX(k), e.getY(k)); break;
            case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN: nativeTouch(0, e.getPointerId(i), e.getX(i), e.getY(i)); break;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP: nativeTouch(2, e.getPointerId(i), e.getX(i), e.getY(i)); break;
            case MotionEvent.ACTION_CANCEL: nativeTouch(3, 0, 0, 0); break;
            default:
        }
        return true;
    }

    @Override public void surfaceCreated(SurfaceHolder h) { }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { nativeSurface(h.getSurface()); }
    @Override public void surfaceDestroyed(SurfaceHolder h) { nativeSurface(null); }
}
