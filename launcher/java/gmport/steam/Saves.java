package gmport.steam;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Replaces the game's saves. What was there goes to files/saves_before/(time) first, and undo() brings it back,
 * keeping what it replaces in the same way, so nothing is ever lost. Settings.sav is not a save and is left alone.
 */
final class Saves {
    private static final String LIST = "files.txt";              // which files the change was about, present or not

    private Saves() { }

    private static File kept(File files) { return new File(files, "saves_before"); }

    /** The newest copy, or null. */
    static File last(File files) {
        File[] l = kept(files).listFiles(f -> new File(f, LIST).isFile() && !f.getName().endsWith(".new"));
        if (l == null || l.length == 0) return null;
        Arrays.sort(l);
        return l[l.length - 1];
    }

    /** `slots`: Islets1.sav and so on, as in the cloud. BACKUP_Islets1.sav is the game's own copy and is left alone. */
    static void put(File files, Map<String, byte[]> slots) throws IOException {
        Map<String, byte[]> all = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> s : slots.entrySet()) {
            if (!s.getKey().matches("Islets[1-3]\\.sav") || s.getValue().length == 0) throw new IOException(s.getKey());
            all.put(s.getKey(), Base.device(s.getValue()));
        }
        change(files, all);
    }

    static void undo(File files) throws IOException {
        File from = last(files);
        if (from == null) throw new IOException("no copy");
        Map<String, byte[]> all = new LinkedHashMap<>();
        for (String n : new String(Files.readAllBytes(new File(from, LIST).toPath()), StandardCharsets.UTF_8).split("\n"))
            if (n.matches("Islets[1-3]\\.sav")) all.put(n, get(new File(from, n)));
        change(files, all);
    }

    private static byte[] get(File f) throws IOException { return f.isFile() ? Files.readAllBytes(f.toPath()) : null; }

    /** null contents: the file should not be there. */
    private static void change(File files, Map<String, byte[]> to) throws IOException {
        if (to.isEmpty()) throw new IOException("nothing to change");
        Map<String, byte[]> old = new LinkedHashMap<>();
        for (String n : to.keySet()) old.put(n, get(new File(files, n)));
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date());
        File done = new File(kept(files), time), fresh = new File(kept(files), time + ".new");
        if (done.exists() || !fresh.mkdirs()) throw new IOException("saves_before");
        for (Map.Entry<String, byte[]> o : old.entrySet()) if (o.getValue() != null) write(new File(fresh, o.getKey()), o.getValue());
        write(new File(fresh, LIST), String.join("\n", old.keySet()).getBytes(StandardCharsets.UTF_8));
        if (!fresh.renameTo(done)) throw new IOException("saves_before");
        try { apply(files, to); }
        catch (IOException e) { apply(files, old); throw e; }
    }

    private static void apply(File files, Map<String, byte[]> m) throws IOException {
        for (Map.Entry<String, byte[]> e : m.entrySet()) {
            File f = new File(files, e.getKey());
            if (e.getValue() == null) { Files.deleteIfExists(f.toPath()); continue; }
            File t = new File(files, e.getKey() + ".tmp");
            write(t, e.getValue());
            Files.move(t.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    private static void write(File f, byte[] b) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); o.getFD().sync(); }
        if (!Arrays.equals(Files.readAllBytes(f.toPath()), b)) throw new IOException(f.getName());
    }
}
