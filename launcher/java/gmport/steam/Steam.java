package gmport.steam;

import android.content.Context;
import android.util.Log;
import in.dragonbra.javasteam.depotdownloader.DepotDownloader;
import in.dragonbra.javasteam.depotdownloader.IDownloadListener;
import in.dragonbra.javasteam.depotdownloader.data.AppItem;
import in.dragonbra.javasteam.depotdownloader.data.DownloadItem;
import in.dragonbra.javasteam.enums.EOSType;
import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.steam.authentication.AuthPollResult;
import in.dragonbra.javasteam.steam.authentication.AuthSessionDetails;
import in.dragonbra.javasteam.steam.authentication.QrAuthSession;
import in.dragonbra.javasteam.steam.authentication.SteamAuthentication;
import in.dragonbra.javasteam.steam.handlers.steamapps.License;
import in.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback;
import in.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud;
import in.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails;
import in.dragonbra.javasteam.steam.handlers.steamuser.SteamUser;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback;
import in.dragonbra.javasteam.steam.steamclient.SteamClient;
import in.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager;
import in.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback;
import java.io.File;
import java.security.SecureRandom;
import java.security.Security;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/** Signs in and downloads the user's own copy of Islets. Never logs the QR address, account or token. */
final class Steam {
    static final int APP = 1669420, DEPOT = 1669421;
    static final long MANIFEST = 6320121424922803719L;           // the build the translator knows
    static final long SIZE = 552795861L;

    interface Screen {
        void status(String text);                                // also goes to the journal
        void step(int n, int of, String text);
        void detail(String text);
        void newer(Cloud.Found f, boolean both);                 // before playing; null: could not be downloaded
        void cloud(Cloud.Found f);                               // offers to use it; null: the cloud could not be read
        void qr(String address);                                 // null: hide
        void progress(float part);                               // below 0: hide
        void idle();
    }

    static final class SignInNeeded extends Exception { SignInNeeded(String m) { super(m); } }

    static {                                                     // Android's own "BC" lacks what Steam needs
        Security.removeProvider("BC");
        Security.addProvider(new BouncyCastleProvider());
    }

    /** One connection, with its callbacks pumped on a thread of its own. */
    private static final class Link implements AutoCloseable {
        final SteamClient client = new SteamClient();
        final CompletableFuture<Void> up = new CompletableFuture<>();
        final CompletableFuture<EResult> logon = new CompletableFuture<>();
        final CompletableFuture<List<License>> licences = new CompletableFuture<>();
        List<License> have;
        volatile long id; volatile int cell;                     // what Steam calls this connection, and where it is
        volatile boolean lost, elsewhere;                        // disconnected; another computer is playing
        private volatile boolean open = true;

        Link() throws Exception { this(25_000); }
        Link(long wait) throws Exception {
            CallbackManager m = new CallbackManager(client);
            m.subscribe(ConnectedCallback.class, c -> up.complete(null));
            m.subscribe(LoggedOnCallback.class, c -> { id = c.getClientInstanceId(); cell = c.getCellID(); logon.complete(c.getResult()); });
            m.subscribe(LicenseListCallback.class, c -> licences.complete(c.getLicenseList()));
            m.subscribe(in.dragonbra.javasteam.steam.handlers.steamuser.callback.PlayingSessionStateCallback.class, c -> elsewhere = c.isPlayingBlocked());
            m.subscribe(DisconnectedCallback.class, c -> {
                lost = true;
                Exception e = new java.io.IOException("Steam closed the connection");
                up.completeExceptionally(e); logon.completeExceptionally(e); licences.completeExceptionally(e);
            });
            Thread t = new Thread(() -> {
                while (open) try { m.runWaitCallbacks(100L); } catch (Throwable e) { Log.w("islets", "callback", e); }
            }, "steam-callbacks");
            t.setDaemon(true);
            t.start();
            client.connect();
            try { up.get(wait, TimeUnit.MILLISECONDS); } catch (Exception e) { close(); throw e; }
        }

        /** The game being played, 0 for none. */
        void playing(int app) {
            var m = new in.dragonbra.javasteam.base.ClientMsgProtobuf<in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed.Builder>(
                    in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed.class, in.dragonbra.javasteam.enums.EMsg.ClientGamesPlayedWithDataBlob);
            if (app != 0) m.getBody().addGamesPlayed(in.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(app));
            client.send(m);
        }

        List<License> signIn(String[] who) throws Exception { logOn(who, 15_000); return licences.get(25, TimeUnit.SECONDS); }

        void logOn(String[] who, long wait) throws Exception {
            LogOnDetails d = new LogOnDetails();
            d.setUsername(who[0]);
            d.setAccessToken(who[1]);
            d.setShouldRememberPassword(true);
            d.setLoginID(1 + new SecureRandom().nextInt(0x7FFFFFF0));   // do not push out Steam on the PC
            client.getHandler(SteamUser.class).logOn(d);
            EResult r = logon.get(wait, TimeUnit.MILLISECONDS);
            if (r == EResult.InvalidPassword || r == EResult.AccessDenied || r == EResult.Expired || r == EResult.Revoked)
                throw new SignInNeeded("Steam no longer accepts the saved sign-in (" + r + "). Please sign in again.");
            if (r != EResult.OK) throw new java.io.IOException("Steam refused the sign-in: " + r);
        }

        @Override public void close() {
            try { client.disconnect(); } catch (Throwable ignored) { }
            open = false;
        }
    }

    private final TokenStore store;
    private final Screen screen;
    final File game;
    private volatile boolean stop, busy;

    Steam(Context c, Screen s) { store = new TokenStore(c); screen = s; game = new File(c.getFilesDir(), "game"); }

    boolean signedIn() { return store.has(); }
    boolean busy() { return busy; }
    boolean downloaded() { return new File(game.getParentFile(), "game.done").exists(); }
    void cancel() { stop = true; }
    void signOut() { store.clear(); }

    interface Job { void run() throws Exception; }
    void start(Job j) {
        if (busy) return;
        busy = true; stop = false;
        new Thread(() -> {
            try { j.run(); }
            catch (Throwable e) {
                while (e instanceof ExecutionException && e.getCause() != null) e = e.getCause();
                Log.w("islets", "failed: " + e.getClass().getName(), e);
                Journal.add("failed: " + e);
                if (e instanceof SignInNeeded) store.clear();
                screen.status("It did not work: " + (e instanceof TimeoutException ? "Steam is not answering, check the internet connection"
                        : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } finally { busy = false; screen.qr(null); screen.progress(-1); screen.idle(); }
        }, "steam-job").start();
    }

    void signIn() {
        start(() -> {
            long end = System.currentTimeMillis() + 10 * 60_000;
            Throwable last = null;
            for (int failed = 0; !stop && System.currentTimeMillis() < end && failed < 12; ) {   // Steam drops an unused code after a while
                screen.status("Connecting to Steam...");
                try (Link l = new Link()) {
                    AuthSessionDetails d = new AuthSessionDetails();
                    d.deviceFriendlyName = "Android (Islets Recomp)";
                    d.clientOSType = EOSType.Android9;
                    d.persistentSession = true;
                    QrAuthSession q = new SteamAuthentication(l.client).beginAuthSessionViaQR(d).get(25, TimeUnit.SECONDS);
                    q.setChallengeUrlChanged(s -> screen.qr(s.getChallengeUrl()));
                    screen.qr(q.getChallengeUrl());
                    screen.status("Open Steam on your phone, choose Steam Guard, scan the code and confirm the sign-in.");
                    CompletableFuture<AuthPollResult> f = q.pollingWaitForResult();
                    while (!stop && System.currentTimeMillis() < end) {
                        AuthPollResult p;
                        try { p = f.get(500, TimeUnit.MILLISECONDS); }
                        catch (TimeoutException e) { continue; }
                        store.save(p.getAccountName(), p.getRefreshToken());
                        screen.qr(null);
                        screen.status("Signed in. You can download the game now.");
                        return;
                    }
                    f.cancel(true);
                } catch (Exception e) { last = e; failed++; Log.w("islets", "qr attempt: " + e); screen.qr(null); Thread.sleep(1500); }
            }
            screen.status(stop ? "Sign-in cancelled." : last == null ? "Time ran out. Start the sign-in again." : "Could not sign in. Please try again.");
        });
    }

    /**
     * Tells Steam that the game is being played for as long as `on` says so, and tries again when the connection is lost.
     * If the account is playing on another computer, that one is left alone and this one waits.
     */
    static void hours(Context c, java.util.function.BooleanSupplier on) {
        boolean said = false;
        for (int wait = 5; on.getAsBoolean(); wait = Math.min(120, wait * 2)) {
            try (Link l = new Link()) {
                l.logOn(new TokenStore(c).load(), 15_000);
                Thread.sleep(1500);                              // Steam says by itself whether another computer is playing
                boolean told = false;
                while (on.getAsBoolean() && !l.lost) {
                    if (!l.elsewhere && !told) {
                        l.playing(APP);
                        told = true;
                        wait = 5;
                        if (!said) Journal.add("Steam is counting the time played.");
                        said = true;
                    } else if (l.elsewhere) told = false;
                    Thread.sleep(500);
                }
                if (told && !l.lost) { l.playing(0); Thread.sleep(700); }
            } catch (InterruptedException e) { return; }
            catch (Exception e) {
                Log.w("islets", "hours", e);
                if (e instanceof SignInNeeded) { Journal.add("The time played is not counted: Steam needs a new sign-in."); return; }
            }
            try { for (int i = 0; i < wait * 2 && on.getAsBoolean(); i++) Thread.sleep(500); } catch (InterruptedException e) { return; }
        }
        Journal.add(said ? "The game is closed, Steam has stopped counting."
                : "Steam did not count this time: no connection, or you are playing on another computer.");
    }

    private String[] saved() throws SignInNeeded {
        try { return store.load(); } catch (Exception e) { throw new SignInNeeded("Could not read the saved sign-in. Please sign in again."); }
    }

    /** Signs in with the saved token. Some of Steam's servers now and then never answer, so a silent one is left for another. */
    private Link enter() throws Exception {
        String[] who = saved();
        for (int n = 1; ; n++) {
            Link l = null;
            try { l = new Link(); l.have = l.signIn(who); return l; }
            catch (Exception e) {
                if (l != null) l.close();
                boolean silent = e instanceof TimeoutException || e instanceof ExecutionException;   // a refusal is final
                if (!silent || stop || n == 3) throw e;
                Journal.add("sign-in: no answer, trying again (" + n + ")");
                Thread.sleep(1500);
            }
        }
    }


    /** Shows the cloud saves and keeps a copy of them apart from the game's; the user decides what happens next. */
    void cloud() {
        start(() -> {
            screen.step(1, 2, "Signing in to Steam");
            try (Link l = enter()) {
                screen.step(2, 2, "Reading the cloud saves");
                Cloud.Found f = Cloud.read(l.client.getHandler(SteamCloud.class), APP, game.getParentFile(), screen);
                screen.status(f.text);
                screen.cloud(f);
            } catch (Exception e) {
                if (!stop) screen.cloud(null);                   // the kept save can be brought back without Steam
                throw e;
            }
        });
    }

    private static final long CHECK = 8_000;                     // the longest a silent Steam may hold the game back

    /** Looks for a newer save in the cloud and then plays. Without an answer the game starts all the same. */
    void check(Runnable play) {
        start(() -> {
            long end = System.currentTimeMillis() + CHECK;
            screen.status("Checking the cloud before playing...");
            Base.Who who = null;
            Cloud.Found f = null;
            try (Link l = new Link(CHECK)) {
                l.logOn(saved(), left(end));
                SteamCloud c = l.client.getHandler(SteamCloud.class);
                who = Cloud.peek(c, APP, game.getParentFile(), left(end));
                if (who == Base.Who.CLOUD || who == Base.Who.BOTH) f = Cloud.read(c, APP, game.getParentFile(), screen);
            } catch (Exception e) { Log.w("islets", "check", e); Journal.add("cloud before playing: " + e); }
            if (stop) { screen.status("Stopped."); return; }
            if (f != null && f.other.isEmpty() && f.own.isEmpty()) who = Base.Who.NOBODY;    // only the ending differed
            if (who == Base.Who.CLOUD || who == Base.Who.BOTH) {
                screen.status("The cloud has a different save.");
                screen.newer(f, who == Base.Who.BOTH);
                return;
            }
            screen.status(who == null ? "The game was started without checking the cloud: Steam did not answer."
                    : "The game is ready. The cloud has nothing newer.");
            play.run();
        });
    }
    private static long left(long end) { return Math.max(1, end - System.currentTimeMillis()); }

    /** `shown` is what the user agreed to: if anything has changed since, they are asked again instead. */
    void send(Cloud.Found shown, Job before) {
        start(() -> {
            before.run();
            screen.step(1, 4, "Signing in to Steam");
            try (Link l = enter()) {
                SteamCloud c = l.client.getHandler(SteamCloud.class);
                File files = game.getParentFile();
                screen.step(2, 4, "Checking the cloud");
                Cloud.Found now = Cloud.read(c, APP, files, screen);
                boolean same = now.change == shown.change && now.own.keySet().equals(shown.own.keySet());
                for (String n : now.own.keySet()) same = same && java.util.Arrays.equals(now.own.get(n), shown.own.get(n));
                if (!same) {
                    screen.status("The saves have just changed, nothing was sent. Please look again.");
                    screen.cloud(now);
                    return;
                }
                if (stop) { screen.status("Stopped, nothing was sent."); return; }
                screen.step(3, 4, "Sending the saves");
                try { Cloud.send(c, APP, l.cell, l.id, files, now); }
                catch (Exception e) {
                    Journal.add("cloud: sending broke off, the cloud may hold only a part; sending again is safe");
                    throw e;
                }
                screen.step(4, 4, "Comparing the cloud with this device");
                for (int n = 1; ; n++) {                         // read back from Steam, byte for byte
                    Cloud.Found then = Cloud.read(c, APP, files, screen);
                    if (then.own.isEmpty()) break;
                    if (n == 3) throw new java.io.IOException("the cloud does not hold what was sent");
                    Thread.sleep(2000);
                }
                screen.status("The save is in Steam Cloud and was checked. The cloud's previous one is kept on this device.");
            }
        });
    }

    void download() { start(this::fetch); }

    /** The download itself; when it is stopped there is no game.done. */
    void fetch() throws Exception {
        File done = new File(game.getParentFile(), "game.done");
        done.delete();
        game.mkdirs();
        if (game.getUsableSpace() < 2L << 30) throw new java.io.IOException("Not enough space: at least 2 GB is needed");
        screen.step(1, 2, "Signing in to Steam");
        try (Link l = enter()) {
            List<License> have = l.have;
            Journal.add("signed in, licences: " + have.size());
            screen.step(2, 2, "Downloading Islets");
            CompletableFuture<Void> end = new CompletableFuture<>();
            long t0 = System.currentTimeMillis();
            try (DepotDownloader dd = new DepotDownloader(l.client, have, false, false, 8, 16)) {
                dd.addListener(new IDownloadListener() {
                    long shown;
                    @Override public void onChunkCompleted(int depot, float part, long packed, long unpacked) {
                        long now = System.currentTimeMillis();
                        if (now - shown < 300) return;
                        shown = now;
                        screen.progress(part);
                        screen.detail(String.format(java.util.Locale.ROOT, "%d of %d MB",
                                unpacked >> 20, SIZE >> 20));
                    }
                    @Override public void onStatusUpdate(String m) { Journal.add("steam: " + m); }
                    @Override public void onDownloadFailed(DownloadItem i, Throwable e) { end.completeExceptionally(e); }
                    @Override public void onDownloadCompleted(DownloadItem i) { end.complete(null); }
                });
                dd.add(new AppItem(APP, false, game.getAbsolutePath(), "public", null, false, "windows", false, "64", false, "english", false,
                        Collections.singletonList(DEPOT), Collections.singletonList(MANIFEST)));
                dd.finishAdding();
                while (true) {
                    if (stop) { screen.status("Download stopped. You can continue it later."); return; }
                    try { end.get(500, TimeUnit.MILLISECONDS); break; } catch (TimeoutException ignored) { }
                }
            }
            long size = 0;
            for (String n : new String[] {"Islets.exe", "data.win", "audiogroup1.dat", "audiogroup2.dat", "audiogroup3.dat", "translation_islets.ini"}) {
                File f = new File(game, n);
                if (!f.isFile() || f.length() == 0) throw new java.io.IOException("Steam did not deliver the file " + n);
                size += f.length();
            }
            done.createNewFile();
            Journal.add("downloaded in " + (System.currentTimeMillis() - t0) / 1000 + " s, main files " + size);
            screen.status("Game downloaded in " + (System.currentTimeMillis() - t0) / 1000 + " s.");
        }
    }
}
