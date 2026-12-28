package gmport.steam;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Turns the downloaded Windows game into a library and a data file for this device. */
final class Builder {
    /** The only build of the game the translator knows. */
    private static final String EXE = "7fba07148586d873ac5a64483e24c0884189f6704c2f3d41e3074a5919b6f6b0";
    private final Context c;
    private final Steam.Screen screen;
    private final File files, game, tools, lib, data, stamp;
    final Engine engine;
    private volatile Process running;
    private volatile boolean stop;

    Builder(Context c, Steam.Screen s) {
        this.c = c; screen = s; files = c.getFilesDir(); engine = new Engine(c, s);
        game = new File(files, "game"); tools = new File(files, "tools"); lib = new File(files, "lib/libyoyo.so");
        data = new File(files, "game.zip"); stamp = new File(files, "game.built");
    }

    /** What the result depends on: the tools in this app and the game. */
    private static String wanted() { return Options.TOOLS + " " + EXE; }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (IOException e) { return ""; }
    }

    boolean ready() { return lib.isFile() && data.isFile() && read(stamp).equals(wanted()); }

    /** Megabytes that a prepared game no longer needs: the Windows files, whose data is in game.zip by now, and the tools. */
    long spare() { return ready() ? (size(game) + size(tools)) >> 20 : 0; }

    private static long size(File f) {
        File[] l = f.listFiles();
        long n = l == null ? f.length() : 0;
        if (l != null) for (File x : l) n += size(x);
        return n;
    }

    /** The engine stays: it cannot be downloaded again. The rest can. */
    long free() {
        long n = spare();
        if (n == 0) return 0;
        new File(files, "game.done").delete();                   // first, so that half a folder never counts as a game
        new File(files, "tools.version").delete();
        wipe(game);
        wipe(tools);
        n -= (size(game) + size(tools)) >> 20;
        Journal.add("freed " + n + " MB");
        return n;
    }

    void cancel() { stop = true; Process p = running; if (p != null) p.destroyForcibly(); }

    private void check() throws IOException { if (stop) throw new IOException("stopped"); }

    void run() throws Exception {
        stop = false;
        long t0 = System.currentTimeMillis();
        if (files.getUsableSpace() < 3L << 30) throw new IOException("Not enough space: at least 3 GB is needed");
        stamp.delete();
        screen.step(1, 4, "Preparing the tools");
        File exe = new File(game, "Islets.exe");
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] b = new byte[1 << 20];
        try (InputStream i = new FileInputStream(exe)) { for (int n; (n = i.read(b)) > 0; ) d.update(b, 0, n); }
        StringBuilder h = new StringBuilder();
        for (byte x : d.digest()) h.append(String.format("%02x", x));
        if (!h.toString().equals(EXE)) throw new IOException("this version of the game is not supported yet");
        engine.verify();
        unpackTools(b);
        File obj = new File(tools, "islets.o");
        String bin = c.getApplicationInfo().nativeLibraryDir;
        try {
            screen.step(2, 4, "Converting the game's code for this device. Keep this app open, the device will get warm.");
            ProcessBuilder p = new ProcessBuilder(bin + "/libgmpy.so", "-I", "tools/build_obj32.py", exe.getPath(), "an/port32.json", obj.getPath());
            p.environment().put("LD_LIBRARY_PATH", new File(tools, "py/lib").getPath());
            p.environment().put("GM_PYHOME", new File(tools, "py").getPath());
            p.environment().put("GM_PROCS", String.valueOf(Math.max(1, Runtime.getRuntime().availableProcessors() - 1)));
            launch(p, "translate");
            screen.step(3, 4, "Linking the game's library");
            lib.getParentFile().mkdirs();
            File fresh = new File(lib.getPath() + ".new");
            fresh.delete();
            List<String> a = new ArrayList<>(Arrays.asList((bin + "/libgmlld.so -flavor gnu -EL --fix-cortex-a53-843419 -z now -z relro --hash-style=gnu"
                    + " --eh-frame-hdr -m aarch64linux -shared -soname libyoyo.so -Bsymbolic --no-undefined -z max-page-size=16384 --build-id -Lsys -o").split(" ")));
            a.add(fresh.getPath());
            a.add("sys/crtbegin_so.o");
            a.add(obj.getPath());
            a.addAll(Arrays.asList(("sys/gm_rt.o sys/gm_input32.o sys/gm_bottom32.o sys/gm_aspect32.o --wrap=_Z23TranslateGamepadButtonMii --wrap=_Z13IO_Start_Stepv "
                    + "--wrap=_Z12Function_AddPKcPFvR6RValueP9CInstanceS4_iPS1_Eib --wrap=_ZN7CCamera5BeginEv --wrap=_ZN7CCamera3EndEv "
                    + "--wrap=_Z12UpdateCamerafffffP7CCamera --wrap=_Z20YYGML_draw_rectangleffffb --wrap=_Z21YYGML_draw_sprite_extP9CInstanceiifffffif "
                    + "--wrap=_Z24YYGML_surface_set_targeti --wrap=_Z26YYGML_surface_reset_targetv --wrap=_Z13Perform_EventP9CInstanceS0_ii "
                    + "--whole-archive " + engine.file.getPath() + " --no-whole-archive"
                    + " -llog -landroid -lEGL -lGLESv2 -lGLESv1_CM -lOpenSLES -lz -lm -ldl -Bstatic -lc++ -Bdynamic -lm sys/builtins.a -l:libunwind.a -ldl -lc"
                    + " sys/builtins.a -l:libunwind.a -ldl sys/crtend_so.o").split(" ")));
            p = new ProcessBuilder(a);
            p.environment().put("LD_LIBRARY_PATH", new File(tools, "lld/lib").getPath());
            launch(p, "link");
            fresh.setReadOnly();
            lib.delete();
            if (!fresh.renameTo(lib)) throw new IOException("could not save the library");
        } finally { obj.delete(); }
        pack(4, 4);
        try (OutputStream o = new FileOutputStream(stamp)) { o.write(wanted().getBytes(StandardCharsets.UTF_8)); }
        long s = (System.currentTimeMillis() - t0) / 1000;
        long freed = free();
        screen.status(String.format(Locale.ROOT, "The game is ready after %d min %d s. You can play.", s / 60, s % 60)
                + (freed > 0 ? String.format(Locale.ROOT, " Leftovers removed: %d MB.", freed) : ""));
    }

    private void unpackTools(byte[] b) throws IOException {
        File mark = new File(files, "tools.version");
        String v = wanted();
        if (read(mark).equals(v)) return;
        mark.delete();
        wipe(tools);
        String root = tools.getCanonicalPath() + "/";
        try (ZipInputStream z = new ZipInputStream(c.getAssets().open("tools.zip"))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                check();
                File f = new File(tools, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new IOException(e.getName());
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) { for (int n; (n = z.read(b)) > 0; ) o.write(b, 0, n); }
            }
        }
        try (OutputStream o = new FileOutputStream(mark)) { o.write(v.getBytes(StandardCharsets.UTF_8)); }
    }

    private static void wipe(File f) {                           // only ever this app's own folders
        File[] l = f.listFiles();
        if (l != null) for (File x : l) wipe(x);
        f.delete();
    }

    private void launch(ProcessBuilder p, String what) throws Exception {
        check();
        p.directory(tools).redirectErrorStream(true);
        p.environment().put("TMPDIR", c.getCacheDir().getPath());
        Process r = running = p.start();
        StringBuilder last = new StringBuilder();
        try (BufferedReader i = new BufferedReader(new InputStreamReader(r.getInputStream(), StandardCharsets.UTF_8))) {
            for (String s; (s = i.readLine()) != null; ) {
                if (s.startsWith("progress ")) {
                    String[] x = s.split(" ");
                    float f = Float.parseFloat(x[1]) / Float.parseFloat(x[2]);
                    screen.progress((float) Math.pow(Math.min(f, 1), 1.32));   // big functions come first and go faster per byte
                    continue;
                }
                if (!s.equals("[]")) Journal.add(what + ": " + s);
                last.setLength(0);
                last.append(s);
            }
        }
        int code = r.waitFor();
        running = null;
        check();
        if (code != 0) throw new IOException(what + ": code " + code + ", " + last);
    }

    /** The engine reads its data from a zip laid out like an APK, stored without compression. */
    private void pack(int step, int of) throws IOException {
        screen.step(step, of, "Preparing the game's data");
        GameZip.make(game, data, Options.TEXT.getBytes(StandardCharsets.UTF_8), x -> { check(); screen.progress(x); });
    }
}
