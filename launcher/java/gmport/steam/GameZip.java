package gmport.steam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Makes game.zip, the data the engine reads, from the downloaded files. */
final class GameZip {
    interface Progress { void at(float part) throws IOException; }   // throws when the user has stopped it

    private static final Pattern SKIP = Pattern.compile("(?i)\\.(exe|dll|bat|sh|win)$|^options\\.ini$| - copy");
    private static final String DIR = "assets/", MAIN = "game.droid";
    /** The text shader compares a vec2 with a number, which GLSL ES refuses. The same length, so nothing moves. */
    private static final byte[] BAD = "(u_aBezier[2] != 0.0)".getBytes(StandardCharsets.US_ASCII), GOOD = "(u_aBezier[2].x!=0.0)".getBytes(StandardCharsets.US_ASCII);
    private static final int TIMES = 2;

    private GameZip() {}

    static void make(File game, File zip, byte[] options, Progress p) throws IOException {
        File fresh = new File(zip.getPath() + ".new");
        File[] l = game.listFiles(File::isFile);
        if (l == null) throw new IOException("no game files");
        Arrays.sort(l);
        long total = 0;
        boolean main = false;
        for (File f : l) { total += 2 * f.length(); main |= f.getName().equals("data.win"); }
        if (!main) throw new IOException("no data.win");
        long[] done = {0};
        try {
            try (OutputStream out = new FileOutputStream(fresh); ZipOutputStream z = new ZipOutputStream(out)) {   // apart: z does not close it when stopped
                z.setMethod(ZipOutputStream.STORED);
                CRC32 k = new CRC32();
                k.update(options);
                entry(z, "options.ini", options.length, k.getValue());
                z.write(options);
                z.closeEntry();
                for (File f : l) {
                    boolean win = f.getName().equals("data.win");
                    if (!win && SKIP.matcher(f.getName()).find()) continue;
                    CRC32 c = new CRC32();
                    pour(f, win, c::update, done, total, p);     // a stored entry needs its checksum first
                    entry(z, win ? MAIN : f.getName().toLowerCase(Locale.ROOT), f.length(), c.getValue());
                    pour(f, win, z::write, done, total, p);
                    z.closeEntry();
                }
            }
            if (!fresh.renameTo(zip)) {                          // in one step on Android; Windows, for tests, does not replace
                zip.delete();
                if (!fresh.renameTo(zip)) throw new IOException("could not save " + zip.getName());
            }
        } finally { fresh.delete(); }
    }

    private interface Sink { void take(byte[] b, int from, int n) throws IOException; }

    private static void pour(File f, boolean win, Sink to, long[] done, long total, Progress p) throws IOException {
        byte[] b = new byte[1 << 20];
        int have = 0, hits = 0;
        try (InputStream i = new FileInputStream(f)) {
            for (boolean more = true; more; ) {
                int n = i.read(b, have, b.length - have);
                more = n > 0;
                if (more) { have += n; done[0] += n; p.at(Math.min(1, (float) done[0] / total)); }
                if (more && have < b.length) continue;           // fill the buffer first
                if (win) hits += mend(b, have);
                int keep = more && win ? BAD.length - 1 : 0;     // the text may lie across two buffers
                to.take(b, 0, have - keep);
                System.arraycopy(b, have - keep, b, 0, keep);
                have = keep;
            }
        }
        if (win && hits != TIMES) throw new IOException("the text shader is not as expected: " + hits);
    }

    private static int mend(byte[] b, int n) {
        int hits = 0;
        for (int x = 0; x <= n - BAD.length; x++) {
            if (b[x] != BAD[0] || b[x + 1] != BAD[1]) continue;
            int k = 2;
            while (k < BAD.length && b[x + k] == BAD[k]) k++;
            if (k == BAD.length) { System.arraycopy(GOOD, 0, b, x, k); hits++; }
        }
        return hits;
    }

    private static void entry(ZipOutputStream z, String name, long size, long crc) throws IOException {
        ZipEntry e = new ZipEntry(DIR + name);
        e.setSize(size); e.setCompressedSize(size); e.setCrc(crc);
        z.putNextEntry(e);
    }

    /** For trying it on the PC: the game's folder, a working folder. */
    public static void main(String[] a) throws Exception {
        File zip = new File(a[1], "game.zip");
        make(new File(a[0]), zip, "[x]\n".getBytes(StandardCharsets.UTF_8), x -> { });
        long size = zip.length(), when = zip.lastModified();
        boolean stopped = false;
        try { make(new File(a[0]), zip, new byte[0], x -> { if (x > 0.3) throw new IOException("stopped"); }); } catch (IOException e) { stopped = true; }
        boolean kept = zip.length() == size && zip.lastModified() == when && !new File(a[1], "game.zip.new").exists();
        System.out.println("made " + size + ", stopped " + stopped + ", kept " + kept);
        if (!stopped || !kept) System.exit(1);
    }
}
