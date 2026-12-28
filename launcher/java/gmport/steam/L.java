package gmport.steam;

import android.content.Context;

/** The launcher's settings. */
final class L {
    static android.content.SharedPreferences prefs(Context c) { return c.getSharedPreferences("launcher", Context.MODE_PRIVATE); }
}
