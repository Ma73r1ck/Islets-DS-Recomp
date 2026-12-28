package gmport.steam;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.security.MessageDigest;

/**
 * GameMaker's engine. It is not part of this app: the user gives the file from their GameMaker installation.
 * GameMaker's server has it only in archives locked for its own installer, so it cannot be fetched from there.
 * Only the exact version the game was made with fits.
 */
final class Engine {
    static final String VERSION = "2022.6.1.40", TERMS = "https://gamemaker.io/legal",
            WHERE = "C:\\ProgramData\\GameMakerStudio2\\Cache\\runtimes\\runtime-" + VERSION;
    private static final String NAME = "libyoyo.a";
    private static final String SUM = "62f54cd992e6c0f7470dd86bc8739535d3ee545b70576c7265b051d949fbe4b0";
    static final String KIND = "arm64-v8a";                      // the processor it is for: the same runtime has others under the same name
    private static final long SIZE = 19_578_424;
    private final Context c;
    private final Steam.Screen screen;
    private final File dir;
    final File file;

    Engine(Context c, Steam.Screen s) {
        this.c = c; screen = s;
        dir = new File(c.getFilesDir(), "engine"); file = new File(dir, NAME);
    }

    boolean ready() { return file.length() == SIZE; }

    static String sum(File f) throws IOException {
        try (InputStream i = new FileInputStream(f)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 18];
            for (int n; (n = i.read(b)) > 0; ) d.update(b, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte x : d.digest()) s.append(String.format("%02x", x));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }

    /** Before each use: a damaged engine would give a damaged game. */
    void verify() throws IOException {
        if (sum(file).equals(SUM)) return;
        file.delete();
        throw new IOException("the engine file is damaged, add it again");
    }

    private void keep(File fresh) throws IOException {
        if (fresh.length() != SIZE || !sum(fresh).equals(SUM))
            throw new IOException("this is not the engine of GameMaker " + VERSION);
        if (!fresh.renameTo(file)) throw new IOException("could not save the engine");
        screen.status("The engine is in place.");
    }

    private File fresh() throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(dir.getPath());
        return new File(dir, NAME + ".new");
    }

    /** libyoyo.a itself, or a zip with it. */
    void from(Uri u) throws Exception {
        File f = fresh();
        screen.step(1, 1, "Copying the engine");
        InputStream raw = c.getContentResolver().openInputStream(u);
        if (raw == null) throw new IOException("the file cannot be opened");
        try (PushbackInputStream i = new PushbackInputStream(raw, 2)) {
            byte[] b = new byte[2];
            int n = i.read(b);
            if (n > 0) i.unread(b, 0, n);
            if (n == 2 && b[0] == 'P' && b[1] == 'K') { if (!Parcel.find(i, KIND, NAME, f)) throw new IOException("this archive has no " + KIND + " / " + NAME); }
            else Parcel.copy(i, f);
            keep(f);
        } finally { f.delete(); }
    }
}
