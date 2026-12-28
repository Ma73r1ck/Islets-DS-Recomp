package gmport;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import com.yoyogames.runner.RunnerJNILib;

/** The game's screen, in a process of its own that ends with it: the engine cannot be started twice in one. */
public final class GameActivity extends Activity {
    private static volatile GameActivity now;
    private GameView view;
    private boolean paused;

    public static GameActivity now() { return now; }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(null);
        now = this;
        RunnerJNILib.ms_context = this;
        try { System.load(getFilesDir() + "/lib/libyoyo.so"); }
        catch (UnsatisfiedLinkError e) {
            Log.e("yoyo", "the game's library", e);
            android.widget.Toast.makeText(this, gmport.steam.Data.broken(this), android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        Display.Mode best = getDisplay().getMode();
        for (Display.Mode m : modes()) if (Math.round(m.getRefreshRate()) == 60) { best = m; break; }   // the game runs at 60
        p.preferredDisplayModeId = best.getModeId();
        getWindow().setAttributes(p);
        getWindow().setDecorFitsSystemWindows(false);
        view = new GameView(this);
        setContentView(view);
        Shape.fit(this, view);
        gmport.steam.ScreenPad.attach(this);
        gmport.steam.Stats.attach(this);
        view.go();
    }

    private java.util.List<Display.Mode> modes() {               // at the present size only
        Display.Mode c = getDisplay().getMode();
        java.util.List<Display.Mode> l = new java.util.ArrayList<>();
        for (Display.Mode m : getDisplay().getSupportedModes())
            if (m.getPhysicalWidth() == c.getPhysicalWidth() && m.getPhysicalHeight() == c.getPhysicalHeight()) l.add(m);
        return l;
    }

    float hertz() { float h = getDisplay().getRefreshRate(); return h < 10 ? 60 : h; }

    @Override public void onWindowFocusChanged(boolean on) {
        super.onWindowFocusChanged(on);
        WindowInsetsController c = getWindow().getInsetsController();
        if (!on || c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsets.Type.systemBars());
    }

    @Override protected void onStart() { super.onStart(); if (view != null) gmport.steam.Playing.on(this); }
    @Override protected void onStop() { super.onStop(); if (view != null) gmport.steam.Playing.off(this); }

    @Override protected void onPause() {
        super.onPause();
        BottomScreen.hideAll();
        if (view == null || paused) return;
        paused = true;
        RunnerJNILib.Pause(0);                                   // the sound stops
        view.pause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (view == null) return;
        BottomScreen.on(this);
        if (!paused) return;
        paused = false;
        RunnerJNILib.Resume(0);
        RunnerJNILib.onGamepadChange();
        view.resume();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    // ---- keys ----
    @SuppressLint("RestrictedApi")
    @Override public boolean dispatchKeyEvent(KeyEvent e) { if (view != null) Pads.key(e); return super.dispatchKeyEvent(e); }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { return view != null && Pads.move(e) || super.dispatchGenericMotionEvent(e); }

    private static boolean pad(KeyEvent e) { return e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK); }
    private static boolean system(int code) {
        return code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_MENU || code >= KeyEvent.KEYCODE_HEADSETHOOK;
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (view != null && code != 0 && !pad(e)) RunnerJNILib.KeyEvent(0, code, e.getUnicodeChar(), e.getSource());
        if (code == KeyEvent.KEYCODE_BACK) { e.startTracking(); return true; }
        return !system(code) || super.onKeyDown(code, e);
    }
    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (view != null && !pad(e)) RunnerJNILib.KeyEvent(1, code, e.getUnicodeChar(), e.getSource());
        return !system(code) || super.onKeyUp(code, e);
    }
    @Override public boolean onKeyLongPress(int code, KeyEvent e) {
        if (code != KeyEvent.KEYCODE_BACK || view == null) return super.onKeyLongPress(code, e);
        RunnerJNILib.BackKeyLongPressEvent();
        return true;
    }
}
