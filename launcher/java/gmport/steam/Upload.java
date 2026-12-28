package gmport.steam;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Sends files to Steam Cloud the way Steam's own client does: announce the batch, send and confirm each file, close
 * the batch. A failure is reported to Steam, so a half-sent file never counts as the save. Nothing is ever deleted.
 */
final class Upload {
    static final class Item {
        final String name; final byte[] data; final Date when; final int platforms;
        Item(String name, byte[] data, Date when, int platforms) { this.name = name; this.data = data; this.when = when; this.platforms = platforms; }
    }

    /** One part of a file as Steam wants it: `body` replaces the file's own bytes when it is given. */
    static final class Part {
        final long from; final int length; final byte[] body; final Object request;
        Part(long from, int length, byte[] body, Object request) { this.from = from; this.length = length; this.body = body; this.request = request; }
    }

    interface Wire {
        long begin(List<String> names) throws Exception;         // the batch's number
        List<Part> file(long batch, Item i, byte[] sha) throws Exception;
        void send(Part p, byte[] body) throws Exception;
        boolean commit(boolean sent, Item i, byte[] sha) throws Exception;
        void end(long batch, boolean ok) throws Exception;
    }

    private Upload() { }

    static void run(Wire w, List<Item> items) throws Exception {
        if (items.isEmpty()) throw new IOException("nothing to send");
        List<String> names = new ArrayList<>();
        for (Item i : items) {
            if (!i.name.matches("(%[A-Za-z]+%([^%]*/)?)?Islets[1-3]\\.sav") || i.data.length == 0) throw new IOException(i.name);
            names.add(i.name);
        }
        long batch = w.begin(names);
        if (batch == 0) throw new IOException("Steam did not accept the request to write");
        try {
            for (Item i : items) one(w, batch, i);
        } catch (Exception e) {
            try { w.end(batch, false); } catch (Exception x) { e.addSuppressed(x); }
            throw e;
        }
        w.end(batch, true);
    }

    private static void one(Wire w, long batch, Item i) throws Exception {
        byte[] sha = MessageDigest.getInstance("SHA-1").digest(i.data);
        List<Part> parts = w.file(batch, i, sha);
        try {
            for (Part p : parts) {
                byte[] b = p.body;
                if (b == null || b.length == 0) {
                    if (p.from < 0 || p.length < 0 || p.from + p.length > i.data.length) throw new IOException("bad part of " + i.name);
                    b = java.util.Arrays.copyOfRange(i.data, (int) p.from, (int) p.from + p.length);
                }
                w.send(p, b);
            }
        } catch (Exception e) {
            try { w.commit(false, i, sha); } catch (Exception x) { e.addSuppressed(x); }
            throw e;
        }
        if (!w.commit(true, i, sha)) throw new IOException("Steam did not confirm the file " + i.name);
    }
}
