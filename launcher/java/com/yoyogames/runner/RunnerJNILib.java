package com.yoyogames.runner;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.WindowManager;
import gmport.GameActivity;
import java.nio.ByteBuffer;

/**
 * The engine's door to Android. libyoyo finds this class and every method below by name, so the names and
 * signatures are fixed; what is behind them is this project's own. What the game never asks for (video, web
 * requests, typing on the screen, notifications) only answers "no" and says so in the log.
 */
public final class RunnerJNILib {
    private RunnerJNILib() {}

    // Read by the engine.
    public static Context ms_context;

    // ---- in the engine ----
    public static native void Startup(String data, String saves, String app, int sleepMargin, boolean delivered);
    public static native int Process(int w, int h, float ax, float ay, float az, int keypad, int turn, float hertz);
    public static native int initGLFuncs(int gl2);
    public static native boolean canFlip();
    public static native void Resume(int x);
    public static native void Pause(int x);
    public static native void SetKeyValue(int what, int number, String text);
    public static native void KeyEvent(int up, int code, int letter, int source);
    public static native void BackKeyLongPressEvent();
    public static native void onGPDeviceAdded(int id, String name, String about, int product, int vendor, int axes, int hats, int buttons);
    public static native void onGPDeviceRemoved(int id);
    public static native void onGPNativeAxis(int id, int axis, float v);
    public static native void onGPNativeHat(int id, int hat, float x, float y);
    public static native void onGPKeyDown(int id, int code);
    public static native void onGPKeyUp(int id, int code);
    public static native void onGamepadChange();
    public static native int jCreateDsMap(String[] keys, String[] texts, double[] numbers);
    public static native void DsMapAddString(int map, String key, String v);
    public static native void CreateAsynEventWithDSMap(int map, int event);
    public static native int CreateVersionDSMap(int sdk, String release, String model, String device, String maker, String abi, String abi2,
                                                String bootloader, String board, String version, String region, String app, boolean keyboard);

    // ---- asked for by the engine ----
    private static final java.util.Set<String> told = java.util.concurrent.ConcurrentHashMap.newKeySet();   // the game asks for some of it every frame
    private static void no(String what) { if (told.add(what)) Log.w("yoyo", "not available in this port: " + what); }
    private static GameActivity game() { return GameActivity.now(); }

    public static Object GetAssetManager() { return gmport.steam.Data.assets(ms_context); }
    public static int DynamicAssetExists(String name) {
        try (java.io.InputStream i = gmport.steam.Data.assets(ms_context).open(name.toLowerCase(java.util.Locale.ROOT))) { return 1; }
        catch (java.io.IOException e) { return 0; }
    }

    /** Never asked for by this game: everything it reads is in its data. */
    public static Object LoadDynamicAsset(String name) { no("asset " + name); return null; }

    public static void PlayMP3(String name, int loop) { no("mp3"); }     // the game's music is Ogg, which the engine plays itself
    public static void StopMP3() {}
    public static void PauseMP3() {}
    public static void ResumeMP3() {}
    public static void SetMP3Volume(float v) {}
    public static boolean PlayingMP3() { return false; }
    public static void analyticsEvent(String s) {}
    public static void analyticsEventExt(String s, String[] more) {}

    public static int GetDefaultFrameBuffer() { return gmport.GameView.frameBuffer; }
    public static int UsingGL2() { return 1; }
    public static void WaitForVsync() { gmport.GameView.waitForScreen(); }
    public static int HasVsyncHandler() { return 1; }

    public static void EnumerateGamepadDevices() { gmport.Pads.look(); }
    public static void ClearGamepads() {}

    @SuppressWarnings("deprecation")
    public static int OsGetInfo() {
        return CreateVersionDSMap(Build.VERSION.SDK_INT, Build.VERSION.RELEASE, Build.MODEL, Build.DEVICE, Build.MANUFACTURER, Build.CPU_ABI, Build.CPU_ABI2,
                Build.BOOTLOADER, Build.BOARD, System.getProperty("os.version", ""), System.getProperty("user.region", ""), "1", false);
    }
    public static void DumpUsedMemory() {}
    public static String GetUDID() { return "none"; }            // nothing that tells one device from another

    public static void powersaveEnable(boolean on) {
        GameActivity a = game();
        if (a != null) a.runOnUiThread(() -> {
            if (on) a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }
    public static void MoveTaskToBack() { GameActivity a = game(); if (a != null) a.runOnUiThread(() -> a.moveTaskToBack(true)); }
    public static void RestrictOrientation(boolean l, boolean p, boolean lf, boolean pf, boolean own) {}   // always landscape, see the manifest
    public static void setSystemUIVisibilityFlags(int flags) {}  // always the whole screen

    public static void OpenURL(String s) {
        try { ms_context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(s)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (RuntimeException e) { Log.w("yoyo", "OpenURL", e); }
    }
    public static boolean isNetworkConnected() {
        try { return ms_context.getSystemService(ConnectivityManager.class).getActiveNetwork() != null; }
        catch (RuntimeException e) { return false; }             // the permission for it is not asked for
    }

    private static ClipboardManager clipboard() { return ms_context.getSystemService(ClipboardManager.class); }
    public static String clipboardGetText() {
        ClipData d = clipboard().getPrimaryClip();
        CharSequence s = d == null || d.getItemCount() == 0 ? null : d.getItemAt(0).getText();
        return s == null ? null : s.toString();
    }
    public static boolean clipboardHasText() { String s = clipboardGetText(); return s != null && !s.isEmpty(); }
    public static void clipboardSetText(String s) { clipboard().setPrimaryClip(ClipData.newPlainText("game", s)); }

    public static int CheckPermission(String p) { return ms_context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED ? 1 : -1; }
    public static void RequestPermission(String p) { no("permission " + p); }

    public static Object CallExtensionFunction(String type, String name, int n, double[] numbers, Object[] others) { no("extension " + type + "." + name); return null; }

    /** The engine shows its own errors this way and ends the game after it returns, so this waits for the button. */
    public static void ShowMessage(String s) {
        Log.i("yoyo", "message: " + s);
        GameActivity a = game();
        if (a == null || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return;
        java.util.concurrent.CountDownLatch read = new java.util.concurrent.CountDownLatch(1);
        a.runOnUiThread(() -> {
            try { new android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setMessage(s.trim()).setCancelable(false).setPositiveButton("OK", null).setOnDismissListener(d -> read.countDown()).show(); }
            catch (RuntimeException e) { read.countDown(); }     // the screen is closing
        });
        try { read.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    public static void ShowMessageAsync(String s, int id) { no("message box"); }
    public static int ShowQuestion(String s) { no("question box"); return 0; }
    public static void ShowQuestionAsync(String s, int id) { no("question box"); }
    public static String InputString(String s, String normal) { no("typing"); return normal; }
    public static void InputStringAsync(String s, String normal, int id) { no("typing"); }
    public static void ShowLogin(String name, String word, int id) { no("sign-in box"); }
    public static void LeaveRating(String text, String yes, String no, String url) { no("rating"); }

    public static void HttpGet(String url, int id) { no("web request"); }
    public static void HttpPost(String url, String data, int id) { no("web request"); }
    public static void HttpRequest(String url, String method, String headers, byte[] data, int id) { no("web request"); }
    public static ByteBuffer[] EnumerateCertificates() { return new ByteBuffer[0]; }
    public static void cloudStringSave(String data, String about, int id) { no("cloud"); }
    public static void cloudSynchronise(int id) { no("cloud"); }

    public static void VirtualKeyboardToggle(boolean on, int type, int enter, int capitals, boolean predict, int[] text) { if (on) no("typing on the screen"); }
    public static boolean VirtualKeyboardGetStatus() { return false; }
    public static int VirtualKeyboardGetHeight() { return 0; }
    public static void OnKeyboardStringSet(int[] text) {}

    public static void PushLocalNotification(float when, String title, String text, String data) { no("notification"); }
    public static int PushGetLocalNotification(int i, int map) { return -1; }
    public static int PushCancelLocalNotification(int i) { return -1; }

    public static void VideoOpen(String path) { no("video"); }
    public static void VideoClose() {}
    public static boolean VideoDraw(ByteBuffer b) { return false; }
    public static double VideoW() { return 0; }
    public static double VideoH() { return 0; }
    public static double VideoStatus() { return 0; }
    public static void VideoSetVolume(double v) {}
    public static void VideoPause() {}
    public static void VideoResume() {}
    public static void VideoEnableLoop(double v) {}
    public static void VideoSeekTo(double v) {}
    public static double VideoGetDuration() { return 0; }
    public static double VideoGetPosition() { return 0; }
    public static double VideoGetStatus() { return 0; }
    public static double VideoGetFormat() { return 0; }
    public static double VideoIsLooping() { return 0; }
    public static double VideoGetVolume() { return 0; }
}
