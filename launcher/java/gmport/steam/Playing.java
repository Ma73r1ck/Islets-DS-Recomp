package gmport.steam;

import android.app.Activity;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * While the game is on the screen, Steam is told so and counts the hours. The game runs in a process of its own;
 * being bound to it keeps this one alive, and ends the count even if the game dies.
 */
public final class Playing extends Service {
    private static ServiceConnection held;                       // in the game's process

    public static void on(Activity a) {
        if (held != null) return;
        ServiceConnection c = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) { }
            @Override public void onServiceDisconnected(ComponentName n) { }
        };
        try { if (a.bindService(new Intent(a, Playing.class), c, Context.BIND_AUTO_CREATE)) held = c; else a.unbindService(c); }
        catch (RuntimeException e) { android.util.Log.w("islets", "hours", e); }           // the game must run without it
    }

    public static void off(Activity a) {
        ServiceConnection c = held;
        held = null;
        try { if (c != null) a.unbindService(c); } catch (RuntimeException e) { android.util.Log.w("islets", "hours", e); }
    }

    private static final AtomicInteger turn = new AtomicInteger();      // in the launcher's process

    @Override public void onCreate() { super.onCreate(); Journal.open(getFilesDir(), null); }

    @Override public IBinder onBind(Intent i) {
        int mine = turn.incrementAndGet();
        if (L.prefs(this).getBoolean("hours", true) && new TokenStore(this).has())
            new Thread(() -> Steam.hours(getApplicationContext(), () -> turn.get() == mine), "steam-hours").start();
        return new android.os.Binder();
    }

    @Override public boolean onUnbind(Intent i) { turn.incrementAndGet(); return false; }
}
