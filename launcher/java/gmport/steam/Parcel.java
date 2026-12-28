package gmport.steam;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Takes one file out of a zip. */
final class Parcel {
    private Parcel() {}

    /** False if the zip has no such file. */
    static boolean find(InputStream from, String folder, String name, File to) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(from, 1 << 16))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (e.getName().contains(folder) && e.getName().replace('\\', '/').endsWith("/" + name)) { copy(z, to); return true; }
        }
        return false;
    }

    static void copy(InputStream i, File to) throws IOException {
        byte[] b = new byte[1 << 16];
        try (OutputStream o = new FileOutputStream(to)) { for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n); }
    }
}
