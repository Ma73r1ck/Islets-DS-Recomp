package gmport;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import com.yoyogames.runner.RunnerJNILib;
import java.util.Locale;
import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.opengles.GL10;

/** The picture. Everything the engine does happens on this view's drawing thread. */
public final class GameView extends GLSurfaceView implements GLSurfaceView.Renderer, GLSurfaceView.EGLConfigChooser, Choreographer.FrameCallback {
    public static volatile int frameBuffer;
    private final GameActivity activity;
    private volatile boolean paused;
    private boolean started, over;
    private int width, height;

    GameView(GameActivity a) {
        super(a);
        activity = a;
        if (RunnerJNILib.initGLFuncs(1) == 0) throw new IllegalStateException("the engine did not find OpenGL ES 2");
        setEGLContextClientVersion(2);
        setEGLConfigChooser(this);
        setRenderer(this);
        setDefaultFocusHighlightEnabled(false);
    }

    // ---- the screen's own rhythm ----
    private static final Object beat = new Object();
    private static long beats;
    private static boolean beating;

    @Override public void doFrame(long at) {
        synchronized (beat) { if (!beating) return; beats++; beat.notifyAll(); }
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** Until the screen starts its next picture. */
    public static void waitForScreen() {
        synchronized (beat) {
            long now = beats, end = System.nanoTime() + 100_000_000L;
            while (beating && beats == now) {
                long left = (end - System.nanoTime()) / 1_000_000;
                if (left <= 0) return;
                try { beat.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    void go() {
        synchronized (beat) { if (beating) return; beating = true; }
        Choreographer.getInstance().postFrameCallback(this);
    }

    void halt() {
        synchronized (beat) { beating = false; beat.notifyAll(); }
        Choreographer.getInstance().removeFrameCallback(this);
    }

    void pause() { onPause(); paused = true; halt(); }
    void resume() { go(); onResume(); paused = false; }

    // ---- drawing ----
    private static int get(EGL10 e, EGLDisplay d, EGLConfig c, int what) { int[] v = new int[1]; return e.eglGetConfigAttrib(d, c, what, v) ? v[0] : 0; }

    /** The deepest colour the device does at full speed without smoothing; then depth, then stencil. */
    @Override public EGLConfig chooseConfig(EGL10 e, EGLDisplay d) {
        int[] want = {EGL10.EGL_RED_SIZE, 5, EGL10.EGL_GREEN_SIZE, 6, EGL10.EGL_BLUE_SIZE, 5, EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, 4 /* ES 2 */, EGL10.EGL_NONE}, n = new int[1];
        EGLConfig[] all = new EGLConfig[256];
        if (!e.eglChooseConfig(d, want, all, all.length, n) || n[0] == 0) throw new IllegalArgumentException("no suitable EGL configuration");
        EGLConfig best = null;
        long top = -1;
        for (int i = 0; i < n[0]; i++) {
            if ((get(e, d, all[i], EGL10.EGL_SURFACE_TYPE) & EGL10.EGL_WINDOW_BIT) == 0) continue;
            long v = (get(e, d, all[i], EGL10.EGL_CONFIG_CAVEAT) == EGL10.EGL_NONE ? 1L << 40 : 0) + ((long) (32 - get(e, d, all[i], EGL10.EGL_SAMPLE_BUFFERS)) << 24)
                    + ((long) get(e, d, all[i], EGL10.EGL_BUFFER_SIZE) << 16) + (get(e, d, all[i], EGL10.EGL_DEPTH_SIZE) << 8) + get(e, d, all[i], EGL10.EGL_STENCIL_SIZE);
            if (v > top) { top = v; best = all[i]; }
        }
        if (best == null) throw new IllegalArgumentException("no EGL configuration for a window");
        Log.i("yoyo", String.format(Locale.ROOT, "picture: %d%d%d%d, depth %d, stencil %d", get(e, d, best, EGL10.EGL_RED_SIZE), get(e, d, best, EGL10.EGL_GREEN_SIZE),
                get(e, d, best, EGL10.EGL_BLUE_SIZE), get(e, d, best, EGL10.EGL_ALPHA_SIZE), get(e, d, best, EGL10.EGL_DEPTH_SIZE), get(e, d, best, EGL10.EGL_STENCIL_SIZE)));
        return best;
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig c) {
        if (started) return;                                     // after a pause the engine loads its textures again itself
        int[] v = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, v, 0);
        frameBuffer = v[0];
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        RunnerJNILib.SetKeyValue(0, Math.hypot(m.widthPixels / m.xdpi, m.heightPixels / m.ydpi) >= 6 ? 1 : 0, "");   // a tablet
        RunnerJNILib.SetKeyValue(1, 0, getContext().getCacheDir().getAbsolutePath());
        RunnerJNILib.SetKeyValue(2, 0, Locale.getDefault().getLanguage());
        RunnerJNILib.SetKeyValue(3, m.densityDpi, "");
        RunnerJNILib.SetKeyValue(4, m.densityDpi, "");
        RunnerJNILib.SetKeyValue(5, android.os.Build.VERSION.SDK_INT, android.os.Build.VERSION.RELEASE);
        RunnerJNILib.SetKeyValue(8, 0, Locale.getDefault().getCountry().isEmpty() ? "zz" : Locale.getDefault().getCountry());
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = w; height = h;
        GLES20.glViewport(0, 0, w, h);
        Log.i("yoyo", "picture: " + w + "x" + h);
    }

    @Override public void onDrawFrame(GL10 gl) {
        if (over) return;
        if (paused) { android.os.SystemClock.sleep(50); return; }
        if (!started) {
            started = true;
            String files = getContext().getFilesDir().getAbsolutePath() + "/";
            RunnerJNILib.Startup(files + "game.zip", files, getContext().getPackageName(), 4, false);
            return;
        }
        gmport.steam.Stats.frame();
        do {                                                     // more than one step when the game is behind
            int r = RunnerJNILib.Process(width, height, 0, 0, 0, 0, 0, activity.hertz());
            if (r == 0) { over = true; Log.i("yoyo", "the game has ended"); activity.runOnUiThread(activity::finish); return; }
            if (r == 2) { started = false; return; }             // game_restart of the whole engine
        } while (!RunnerJNILib.canFlip());
        Shape.follow(activity, this);
    }

    // ---- a finger is not a mouse: it would be an attack ----
    @SuppressWarnings("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) { return true; }

}
