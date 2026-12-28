package gmport;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.io.File;
import java.io.IOException;

/**
 * The shape of the picture, chosen in the game's own list of resolutions (gm_aspect32.cpp): the whole screen, or 4:3 in
 * its middle with black around it, drawn as finely as the screen is or at 1280x960. The file files/shape43.on keeps the
 * last choice, so that the next start has it from the first picture: empty, or with "3" in it for 1280x960.
 */
final class Shape {
    private Shape() {}
    private static int last;
    private static volatile boolean old, small;                  // 4:3; at 1280x960

    /** The game's choice: 0 not known yet, 1 the whole screen, 2 4:3, 3 4:3 at 1280x960. In the game's library. */
    private static native int wanted();

    private static File file(GameActivity a) { return new File(a.getFilesDir(), "shape43.on"); }

    /** After setContentView of the game's screen. */
    static void fit(GameActivity a, View game) {
        old = file(a).exists();
        small = old && file(a).length() > 0;
        a.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        DisplayMetrics m = new DisplayMetrics();
        a.getDisplay().getRealMetrics(m);
        size(game, m.widthPixels, m.heightPixels);               // right from the first picture, then exact
        ((View) game.getParent()).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) v.post(() -> size(game, v.getWidth(), v.getHeight()));
        });
    }

    /** From the drawing thread, after each step of the game. */
    static void follow(GameActivity a, View game) {
        int n = wanted();
        if (n == last || n == 0) return;
        last = n;
        old = n > 1;
        small = n == 3;
        try { if (old) java.nio.file.Files.write(file(a).toPath(), small ? new byte[] {'3'} : new byte[0]); else file(a).delete(); } catch (IOException e) { Log.w("yoyo", "shape43.on", e); }
        a.runOnUiThread(() -> { View v = (View) game.getParent(); if (v != null) size(game, v.getWidth(), v.getHeight()); });
    }

    private static boolean fixed;
    private static void size(View game, int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (small != fixed) {                                    // the screen itself then makes the picture larger
            fixed = small;
            android.view.SurfaceHolder s = ((android.view.SurfaceView) game).getHolder();
            if (small) s.setFixedSize(1280, 960); else s.setSizeFromLayout();
        }
        int gw = old ? Math.min(w, h * 4 / 3) : -1, gh = old ? Math.min(h, w * 3 / 4) : -1;
        ViewGroup.LayoutParams now = game.getLayoutParams();
        if (now.width != gw || now.height != gh) game.setLayoutParams(new FrameLayout.LayoutParams(gw, gh, Gravity.CENTER));
    }
}
