package gmport.steam;

import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.enums.ESteamRealm;
import in.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState;
import in.dragonbra.javasteam.steam.handlers.steamcloud.AppFileChangeList;
import in.dragonbra.javasteam.steam.handlers.steamcloud.AppFileInfo;
import in.dragonbra.javasteam.steam.handlers.steamcloud.AppUploadBatchResponse;
import in.dragonbra.javasteam.steam.handlers.steamcloud.FileDownloadInfo;
import in.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadBlockDetails;
import in.dragonbra.javasteam.steam.handlers.steamcloud.FileUploadInfo;
import in.dragonbra.javasteam.steam.handlers.steamcloud.HttpHeaders;
import in.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.Dispatchers;
import org.json.JSONObject;

/**
 * Copies the game's Steam Cloud files into files/cloud, a folder the game does not read; read() only asks and
 * downloads. send() is the one place that writes to Steam. The addresses of the files are never logged.
 */
final class Cloud {
    private static final int MOST = 8 << 20;                     // a save is some kilobytes; anything huge is a mistake

    private Cloud() { }

    /** What was read: a text for the user and the saved games that differ from this device's. */
    static final class Found {
        final String text;
        final TreeMap<String, byte[]> other = new TreeMap<>();
        final TreeMap<String, byte[]> own = new TreeMap<>();     // this device's saves that the cloud does not have
        final TreeMap<String, Integer> names = new TreeMap<>();  // every file in the cloud and the systems it is for
        long change, build;                                      // the cloud's state when it was read
        Found(String text) { this.text = text; }
    }

    /** `files` is the app's folder, where the game keeps its saves. */
    static Found read(SteamCloud steam, int app, File files, Steam.Screen screen) throws Exception {
        AppFileChangeList list = steam.getAppFileListChange(app).get(25, TimeUnit.SECONDS);
        int n = list.getFiles().size(), i = 0;
        Journal.add("cloud: change " + list.getCurrentChangeNumber() + ", files " + n + ", folders " + list.getPathPrefixes());
        File fresh = new File(files, "cloud.new"), kept = new File(files, "cloud");
        wipe(fresh);
        TreeMap<String, byte[]> saves = new TreeMap<>(), other = new TreeMap<>();
        TreeMap<String, Long> when = new TreeMap<>();
        boolean same = true;
        TreeMap<String, Integer> names = new TreeMap<>();
        TreeSet<String> split = new TreeSet<>();
        for (AppFileInfo f : list.getFiles()) {
            if (f.getPersistState() != ECloudStoragePersistState.k_ECloudStoragePersistStatePersisted) continue;   // deleted
            int at = f.getPathPrefixIndex();
            String folder = at >= 0 && at < list.getPathPrefixes().size() ? list.getPathPrefixes().get(at) : "";
            String name = folder.isEmpty() || folder.endsWith("/") || folder.endsWith("%") ? folder + f.getFilename() : folder + "/" + f.getFilename();
            byte[] b = fetch(steam, app, name, f);
            names.put(name, f.getPlatformsToSync());
            File to = new File(fresh, name.replaceAll("[^A-Za-z0-9._/-]", "_"));
            if (!to.getCanonicalPath().startsWith(fresh.getCanonicalPath() + "/")) throw new IOException(name);
            to.getParentFile().mkdirs();
            Files.write(to.toPath(), b);
            to.setLastModified(f.getTimestamp().getTime());
            b = Base.cloud(b);
            byte[] twin = saves.get(to.getName());               // the same name in two folders of the cloud
            if (twin != null && !Arrays.equals(twin, b)) { same = false; split.add(to.getName()); }
            long time = f.getTimestamp().getTime();
            if (twin == null || time > when.get(to.getName())) { saves.put(to.getName(), b); when.put(to.getName(), time); }
            Journal.add("cloud: " + name + ", " + b.length + " B, " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(f.getTimestamp()) + ", checked");
            screen.progress((float) ++i / n);
        }
        fresh.mkdirs();
        wipe(kept);
        if (!fresh.renameTo(kept)) throw new IOException("cloud");
        if (!same) Journal.add("cloud: two copies differ, the newer one is used");
        StringBuilder s = new StringBuilder();
        TreeMap<String, byte[]> send = new TreeMap<>();
        for (int slot = 1; slot <= 3; slot++) {                  // the ones the game itself takes from the cloud
            String name = "Islets" + slot + ".sav";
            File f = new File(files, name);
            byte[] own = f.isFile() ? Base.cloud(Files.readAllBytes(f.toPath())) : null, c = saves.get(name);
            if (own == null && c == null) continue;
            boolean equal = Arrays.equals(own, c);
            if (equal && !split.contains(name)) Base.same(files, name, Base.sum(own));
            if (!equal && c != null && about(c) != null) other.put(name, c);
            if ((!equal || split.contains(name)) && own != null && about(own) != null) send.put(name, own);
            String line = "Slot " + slot + ". Cloud: " + (c == null ? "empty" : say(c))
                    + ". This device: " + (own == null ? "empty" : say(own)) + ".";
            s.append(s.length() == 0 ? "" : "\n").append(line);
        }
        Found r = new Found(s.length() == 0 ? "There are no saves in the cloud or on this device." : s.toString());
        r.other.putAll(other);
        r.own.putAll(send);
        r.names.putAll(names);
        r.change = list.getCurrentChangeNumber();
        r.build = list.getAppBuildIDHwm();
        return r;
    }

    /** Who has a newer save, from the list of files alone: quick, downloads nothing. */
    static Base.Who peek(SteamCloud steam, int app, File files, long wait) throws Exception {
        AppFileChangeList list = steam.getAppFileListChange(app).get(wait, TimeUnit.MILLISECONDS);
        TreeMap<String, AppFileInfo> cloud = new TreeMap<>();
        for (AppFileInfo f : list.getFiles()) {
            if (f.getPersistState() != ECloudStoragePersistState.k_ECloudStoragePersistStatePersisted) continue;
            String name = f.getFilename().substring(f.getFilename().lastIndexOf('/') + 1);
            AppFileInfo twin = cloud.get(name);
            if (name.matches("Islets[1-3]\\.sav") && (twin == null || f.getTimestamp().after(twin.getTimestamp()))) cloud.put(name, f);
        }
        Map<String, String> base = Base.load(files);
        Base.Who all = Base.Who.NOBODY;
        for (Map.Entry<String, AppFileInfo> e : cloud.entrySet()) {
            File f = new File(files, e.getKey());
            String own = f.isFile() ? Base.sum(Files.readAllBytes(f.toPath())) : null, there = Base.hex(e.getValue().getShaFile());
            Base.Who w = Base.compare(own, there, base.get(e.getKey()));
            if (w == Base.Who.NOBODY) Base.same(files, e.getKey(), own);
            if (w.compareTo(all) > 0) all = w;
        }
        Journal.add("cloud before playing: change " + list.getCurrentChangeNumber() + ", gone on since: " + all);
        return all;
    }

    /**
     * Puts this device's saves in the cloud. `now` was read a moment ago and is what gets replaced: it is copied to
     * files/cloud_before/(time) first. Settings are never sent: the game keeps them on each device.
     */
    static void send(SteamCloud steam, int app, int cell, long client, File files, Found now) throws Exception {
        List<Upload.Item> items = new ArrayList<>();
        for (Map.Entry<String, byte[]> s : now.own.entrySet()) {
            TreeSet<String> to = new TreeSet<>();
            to.add(s.getKey());                                  // the game writes there itself (steam_file_write), without a folder
            for (String n : now.names.keySet()) if (n.endsWith("/" + s.getKey()) || n.endsWith("%" + s.getKey())) to.add(n);
            Date when = new Date(new File(files, s.getKey()).lastModified());
            for (String n : to) items.add(new Upload.Item(n, s.getValue(), when, now.names.getOrDefault(n, -1)));
        }
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date());
        copy(new File(files, "cloud"), new File(files, "cloud_before/" + time));
        Journal.add("cloud: the present files are kept in cloud_before/" + time);
        CoroutineScope scope = CoroutineScopeKt.CoroutineScope(Dispatchers.getIO());
        Upload.run(new Upload.Wire() {
            @Override public long begin(List<String> names) throws Exception {
                AppUploadBatchResponse r = steam.beginAppUploadBatch(app, "AYN Thor", names, new ArrayList<>(), client, now.build).get(25, TimeUnit.SECONDS);
                Journal.add("cloud: sending " + names.size() + " files, change " + r.getAppChangeNumber());
                return r.getBatchID();
            }
            @Override public List<Upload.Part> file(long batch, Upload.Item i, byte[] sha) throws Exception {
                FileUploadInfo u = steam.beginFileUpload(app, i.data.length, i.data.length, sha, i.when, i.name, i.platforms, cell, false, false, null, batch, scope).get(25, TimeUnit.SECONDS);
                if (u.getEncryptFile()) throw new IOException("Steam wants encryption: " + i.name);
                List<Upload.Part> l = new ArrayList<>();
                for (FileUploadBlockDetails b : u.getBlockRequests()) l.add(new Upload.Part(b.getBlockOffset(), b.getBlockLength(), b.getExplicitBodyData(), b));
                return l;
            }
            @Override public void send(Upload.Part p, byte[] body) throws Exception { put((FileUploadBlockDetails) p.request, body); }
            @Override public boolean commit(boolean sent, Upload.Item i, byte[] sha) throws Exception {
                boolean ok = steam.commitFileUpload(sent, app, sha, i.name).get(25, TimeUnit.SECONDS);
                Journal.add("cloud: " + i.name + ", " + i.data.length + " B, " + (sent && ok ? "sent" : "not sent"));
                return ok;
            }
            @Override public void end(long batch, boolean ok) throws Exception {
                steam.completeAppUploadBatch(app, batch, ok ? EResult.OK : EResult.Fail).get(25, TimeUnit.SECONDS);
            }
        }, items);
    }

    private static void put(FileUploadBlockDetails d, byte[] body) throws Exception {
        if (!d.getUseHttps()) throw new IOException("no https");
        HttpURLConnection c = (HttpURLConnection) new URL("https://" + d.getUrlHost() + d.getUrlPath()).openConnection();
        try {
            c.setConnectTimeout(20_000); c.setReadTimeout(20_000);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod(d.getHttpMethod() == 3 ? "POST" : "PUT");       // Steam's numbers: 3 POST, 4 PUT
            if (d.getHttpMethod() != 3 && d.getHttpMethod() != 4) throw new IOException("method " + d.getHttpMethod());
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            for (HttpHeaders h : d.getRequestHeaders())
                if (!h.getName().equalsIgnoreCase("Content-Length") && !h.getName().equalsIgnoreCase("Host")) c.setRequestProperty(h.getName(), h.getValue());
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            int code = c.getResponseCode();
            if (code < 200 || code > 299) throw new IOException("Steam's storage refused: HTTP " + code);
        } finally { c.disconnect(); }
    }

    private static void copy(File from, File to) throws IOException {
        File[] l = from.listFiles();
        if (l == null) { Files.copy(from.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES); return; }
        if (!to.mkdirs()) throw new IOException("cloud_before");
        for (File f : l) copy(f, new File(to, f.getName()));
    }

    private static byte[] fetch(SteamCloud steam, int app, String name, AppFileInfo f) throws Exception {
        FileDownloadInfo d = steam.clientFileDownload(app, name, ESteamRealm.SteamGlobal, false).get(25, TimeUnit.SECONDS);
        if (d.getUrlHost().isEmpty()) throw new IOException("Steam did not deliver the file " + name);
        if (d.getEncrypted()) throw new IOException("the cloud file is encrypted: " + name);
        if (!d.getUseHttps()) throw new IOException("no https: " + name);
        HttpURLConnection c = (HttpURLConnection) new URL("https://" + d.getUrlHost() + d.getUrlPath()).openConnection();
        byte[] b;
        try {
            c.setConnectTimeout(20_000); c.setReadTimeout(20_000);
            c.setRequestProperty("Accept-Encoding", "identity");
            for (HttpHeaders h : d.getRequestHeaders()) c.setRequestProperty(h.getName(), h.getValue());
            if (c.getResponseCode() != 200) throw new IOException(name + ": HTTP " + c.getResponseCode());
            try (InputStream i = c.getInputStream()) { b = all(i); }
        } finally { c.disconnect(); }
        if (d.getFileSize() != d.getRawFileSize() && b.length > 1 && b[0] == 'P' && b[1] == 'K')
            try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(b))) { z.getNextEntry(); b = all(z); }   // sent packed
        if (b.length != f.getRawFileSize() || !Arrays.equals(MessageDigest.getInstance("SHA-1").digest(b), f.getShaFile()))
            throw new IOException("the cloud file arrived damaged: " + name);
        return b;
    }

    private static byte[] all(InputStream i) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 14];
        for (int n; (n = i.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > MOST) throw new IOException("too big"); }
        return o.toByteArray();
    }

    /** Time played and part of the game done, as in the game's own list of saves. */
    static String about(byte[] b) {
        try {
            JSONObject m = new JSONObject(new String(b, StandardCharsets.UTF_8).replace("\0", "")).getJSONObject("main");
            long min = (long) m.getDouble("gametimer") / 60_000;
            return String.format(Locale.ROOT, "%d:%02d, ", min / 60, min % 60) + new java.text.DecimalFormat("0.#").format(m.getDouble("percent")) + "%";
        } catch (Exception e) { return null; }                   // not a save: never offered to the game
    }
    private static String say(byte[] b) { String s = about(b); return s == null ? "unreadable" : s; }

    private static void wipe(File f) {                           // only ever this class's own folders
        File[] l = f.listFiles();
        if (l != null) for (File x : l) wipe(x);
        f.delete();
    }
}
