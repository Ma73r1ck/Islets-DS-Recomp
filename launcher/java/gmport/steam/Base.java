package gmport.steam;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;

/**
 * Remembers the save the cloud and this device last had in common. Without it a difference says nothing about who
 * played last, and playing on this device alone would look like news from the cloud.
 */
final class Base {
    enum Who { NOBODY, DEVICE, CLOUD, BOTH }                     // who has gone on since then

    private Base() { }

    /** Sums of the save here, in the cloud and of the last common one; null: there is none. */
    static Who compare(String own, String cloud, String base) {
        if (cloud == null) return Who.DEVICE;
        if (cloud.equals(own)) return Who.NOBODY;
        if (cloud.equals(base)) return Who.DEVICE;
        return own == null || own.equals(base) ? Who.CLOUD : Who.BOTH;
    }

    /**
     * The game ends its own file with a zero byte and sends the same text to Steam without it. `cloud` is the form in
     * Steam Cloud, `device` the one on the disk; everything is compared in the first.
     */
    static byte[] cloud(byte[] b) {
        int n = b.length;
        while (n > 0 && b[n - 1] == 0) n--;
        return java.util.Arrays.copyOf(b, n);
    }
    static byte[] device(byte[] b) { byte[] c = cloud(b); return java.util.Arrays.copyOf(c, c.length + 1); }

    static String sum(byte[] b) throws Exception { return hex(MessageDigest.getInstance("SHA-1").digest(cloud(b))); }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    private static File file(File files) { return new File(files, "cloud_base.txt"); }

    static synchronized Map<String, String> load(File files) {
        Map<String, String> m = new TreeMap<>();
        try {
            for (String l : new String(Files.readAllBytes(file(files).toPath()), StandardCharsets.UTF_8).split("\n"))
                if (l.matches("[0-9a-f]{40} Islets[1-3]\\.sav")) m.put(l.substring(41), l.substring(0, 40));
        } catch (IOException e) { /* nothing in common yet */ }
        return m;
    }

    static synchronized void same(File files, String name, String sum) throws IOException {
        Map<String, String> m = load(files);
        if (sum.equals(m.put(name, sum))) return;
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) s.append(e.getValue()).append(' ').append(e.getKey()).append('\n');
        File t = new File(files, "cloud_base.txt.tmp");
        Files.write(t.toPath(), s.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(t.toPath(), file(files).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
