package gmport.steam;

import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** What the app did, on screen and in files/log.txt. Addresses are left out: some carry access keys. */
final class Journal {
    private static final int KEEP = 400;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static File file;
    private static volatile Runnable changed;

    static synchronized void open(File dir, Runnable onChange) {
        if (onChange != null) changed = onChange;                // the hours service only writes
        if (file != null) return;
        file = new File(dir, "log.txt");
        try {
            for (String s : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n")) if (!s.isEmpty()) keep(s);
            Files.write(file.toPath(), (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }                          // no log yet
    }

    private static void keep(String s) { lines.add(s); while (lines.size() > KEEP) lines.remove(); }

    static void add(String s) {
        s = s.replaceAll("(?i)\\b[a-z][a-z0-9.+-]*://\\S+", "[address]").replace('\n', ' ');
        if (s.length() > 300) s = s.substring(0, 300);
        Log.i("islets", s);
        synchronized (Journal.class) {
            s = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + "  " + s;
            keep(s);
            if (file != null) try (FileWriter w = new FileWriter(file, true)) { w.write(s + "\n"); } catch (Exception e) { Log.w("islets", "log file: " + e); }
        }
        Runnable r = changed;
        if (r != null) r.run();
    }

    static synchronized String text() { return String.join("\n", lines); }
}