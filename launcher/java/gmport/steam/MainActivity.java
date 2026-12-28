package gmport.steam;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

public final class MainActivity extends Activity implements Steam.Screen {
    private Steam steam;
    private TextView text, info, log;
    private android.widget.ScrollView logs;
    private String detail = "";
    private float part = -1;
    private long since;
    private boolean logDue;
    private ImageView code;
    private ProgressBar bar;
    private Button main, stop, cloud, options;            // main: whatever comes next, from signing in to playing
    private LinearLayout columns;
    private TextView saved;
    private Settings settings;                                   // over everything while open
    private android.widget.FrameLayout root;
    private View row;
    private boolean worked;
    private Builder builder;
    private LinearLayout left;
    private Second second;                                       // the journal's place when there are two screens

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private Button button(LinearLayout to, String s, Runnable r) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTypeface(android.graphics.Typeface.SERIF);
        b.setLetterSpacing(0.04f);
        b.setTextColor(new android.content.res.ColorStateList(new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}}, new int[] {0xFFFFFFFF, 0xFFFFFFFF, CREAM}));
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
        d.addState(new int[] {android.R.attr.state_pressed}, frame(0x66FFB45A, CREAM));
        d.addState(new int[] {android.R.attr.state_focused}, frame(0x40FFB45A, CREAM));
        d.addState(new int[0], frame(0x59000A0C, 0x40FFE3B5));
        b.setBackground(d);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(16), dp(6), dp(16), dp(6));
        b.setOnClickListener(v -> { r.run(); idle(); });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(8);
        to.addView(b, p);
        return b;
    }

    private static final int CREAM = 0xFFFFE3B5;                 // warm, like firelight

    private android.graphics.drawable.Drawable frame(int fill, int edge) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(1), edge);
        g.setCornerRadius(dp(4));
        return g;
    }

    @Override public void onWindowFocusChanged(boolean on) {
        super.onWindowFocusChanged(on);
        android.view.WindowInsetsController c = getWindow().getInsetsController();
        if (!on || c == null) return;
        c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(android.view.WindowInsets.Type.systemBars());
    }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Journal.open(getFilesDir(), this::showLog);
        ScreenPad.firstTime(this);
        steam = new Steam(getApplicationContext(), this);
        builder = new Builder(getApplicationContext(), this);
        LinearLayout row = new LinearLayout(this);
        this.row = row;
        left = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(40), dp(20), dp(32), dp(20));
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(125));
        lp.bottomMargin = dp(12);
        left.addView(new Look.Name(this), lp);
        text = new TextView(this);
        text.setTypeface(android.graphics.Typeface.SERIF);
        text.setGravity(Gravity.CENTER_HORIZONTAL);
        text.setTextSize(18);
        text.setTextColor(Color.WHITE);
        text.setPadding(0, 0, 0, dp(8));
        left.addView(text);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFFB45A));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFFFB45A));
        left.addView(bar, new LinearLayout.LayoutParams(-1, dp(24)));
        info = new TextView(this);
        info.setTextSize(15);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setTextColor(0xFFB0BEC5);
        info.setPadding(0, 0, 0, dp(4));
        left.addView(info);
        columns = new LinearLayout(this);
        columns.setBaselineAligned(false);
        LinearLayout one = column("SAVES"), two = column("GAME");
        saved = note(one, "");
        cloud = button(one, "", () -> { if (steam.signedIn()) steam.cloud(); else steam.signIn(); });
        note(two, "Islets");
        options = button(two, "Settings", this::openSettings);
        left.addView(columns, new LinearLayout.LayoutParams(-1, -2));
        main = button(left, "", this::next);
        main.setTextSize(21);
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();   // stands out even untouched
        d.addState(new int[] {android.R.attr.state_pressed}, frame(0xA6FFB45A, 0xFFFFFFFF));
        d.addState(new int[] {android.R.attr.state_focused}, frame(0x80FFB45A, 0xFFFFFFFF));
        d.addState(new int[0], frame(0x4DFFB45A, CREAM));
        main.setBackground(d);
        main.setPadding(dp(16), dp(6), dp(16), dp(6));
        main.setMinHeight(dp(56));
        main.setMinimumHeight(dp(56));
        ((LinearLayout.LayoutParams) main.getLayoutParams()).topMargin = dp(18);
        stop = button(left, "Stop", () -> { steam.cancel(); builder.cancel(); });
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        code = new ImageView(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = dp(32);
        row.addView(code, p);
        log = new TextView(this);
        log.setTextSize(12);
        log.setTextColor(0xFF90A4AE);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        logs = new android.widget.ScrollView(this);
        logs.setBackground(frame(0x8C000608, 0x33FFE3B5));
        logs.setPadding(dp(12), dp(8), dp(12), dp(8));
        logs.addView(log);
        p = new LinearLayout.LayoutParams(0, -1, 1);
        p.leftMargin = dp(32);
        row.addView(logs, p);
        android.widget.FrameLayout all = new android.widget.FrameLayout(this);
        all.setBackgroundColor(Color.BLACK);
        all.addView(new Look.Sky(this), new android.widget.FrameLayout.LayoutParams(-1, -1));
        all.addView(row, new android.widget.FrameLayout.LayoutParams(-1, -1));
        root = all;
        setContentView(all);
        text.setText(!builder.ready() && !builder.engine.ready() ? "First the GameMaker engine: the game cannot be prepared without it."
                : !builder.ready() && steam.downloaded() ? "The game is downloaded. Preparing it takes a few minutes."
                : !steam.signedIn() ? "Sign in to your Steam account. No password is needed."
                : builder.ready() ? "The game is ready." : "The sign-in is saved. You can download the game.");
        code.setVisibility(View.GONE);
        bar.setVisibility(View.GONE);
        info.setVisibility(View.GONE);
        showLog();
        idle();
        if (s != null && s.getBoolean("settings")) openSettings();
        else if (s == null && L.prefs(this).getBoolean("auto", false) && builder.ready()) left.post(this::play);
    }

    @Override protected void onSaveInstanceState(Bundle s) { super.onSaveInstanceState(s); s.putBoolean("settings", settings != null); }

    /** The system's question box in the colours of the game. */
    private final class Box extends android.app.AlertDialog.Builder {
        Box() { super(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert); }

        @Override public android.app.AlertDialog.Builder setTitle(CharSequence s) {
            TextView t = new TextView(MainActivity.this);
            t.setText(s);
            t.setTextSize(20);
            t.setTypeface(android.graphics.Typeface.SERIF);
            t.setTextColor(CREAM);
            t.setPadding(dp(24), dp(18), dp(24), dp(4));
            return setCustomTitle(t);
        }

        @Override public android.app.AlertDialog show() {
            android.app.AlertDialog d = super.show();
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(frame(0xF7050B0D, 0x99FFE3B5), dp(16)));
            for (int i : new int[] {android.app.AlertDialog.BUTTON_POSITIVE, android.app.AlertDialog.BUTTON_NEGATIVE}) {
                Button b = d.getButton(i);
                if (b == null) continue;
                b.setAllCaps(false);
                b.setTypeface(android.graphics.Typeface.SERIF);
                b.setTextColor(new android.content.res.ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {0xFFFFFFFF, CREAM}));
                android.graphics.drawable.StateListDrawable g = new android.graphics.drawable.StateListDrawable();
                g.addState(new int[] {android.R.attr.state_pressed}, frame(0x66FFB45A, CREAM));
                g.addState(new int[] {android.R.attr.state_focused}, frame(0x40FFB45A, CREAM));
                g.addState(new int[0], new android.graphics.drawable.ColorDrawable(0));
                b.setBackground(g);
            }
            TextView m = d.findViewById(android.R.id.message);
            if (m != null) m.setTextColor(0xFFD5DDE0);
            return d;
        }
    }

    private LinearLayout column(String name) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView t = note(l, name);
        t.setTextSize(12);
        t.setLetterSpacing(0.12f);
        t.setTextColor(0xFFB79B6E);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        if (columns.getChildCount() > 0) p.leftMargin = dp(20);
        columns.addView(l, p);
        return l;
    }

    private TextView note(LinearLayout to, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        t.setTextColor(0xFFB0BEC5);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(2), dp(2), 0, 0);
        to.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    private void play() {
        if (steam.signedIn() && L.prefs(this).getBoolean("check", true)) steam.check(this::launch); else launch();
        idle();
    }

    private void next() {
        if (builder.ready()) play();
        else if (!builder.engine.ready()) askEngine();           // before the long download, which is of no use without it
        else if (steam.downloaded()) steam.start(builder::run);
        else if (steam.signedIn()) steam.download();
        else steam.signIn();
    }

    /** The engine belongs to others and is not in this app, so what is about to be fetched, and from whom, is said first. */
    private void about() {
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(dp(24), dp(4), dp(24), 0);
        if (!Options.REPO.isEmpty()) button(all, "Check for updates", () -> updates(true));
        button(all, "Licences of the libraries", this::licences);
        new Box().setTitle("Islets Recomp " + version())
                .setMessage("An unofficial app for running Islets on Android. It is not affiliated with or endorsed by the makers of the game, GameMaker or Valve.\n\nIt contains no files of the game or of the GameMaker engine. You need your own copy of the game on Steam and the engine file from your own GameMaker. All names belong to their owners.")
                .setView(all).setNegativeButton("Close", null).show();
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return "0"; }
    }

    /** Once a day by itself, or when asked. A failure is only told to the one who asked. */
    private void updates(boolean asked) {
        android.content.SharedPreferences p = L.prefs(this);
        long now = System.currentTimeMillis(), last = p.getLong("updates.at", 0);
        if (Options.REPO.isEmpty() || !asked && (!p.getBoolean("updates", true) || now >= last && now - last < 86_400_000L)) return;
        new Thread(() -> {
            try {
                String v = Updates.latest(Options.REPO);
                p.edit().putLong("updates.at", now).putString("updates.version", v).apply();
                runOnUiThread(() -> offer(asked));
            } catch (Exception e) {
                Journal.add("updates: " + e.getMessage());
                if (asked) runOnUiThread(() -> { if (!isFinishing()) new Box().setTitle("Could not check")
                        .setMessage("GitHub did not answer. Try again later.").setNegativeButton("Close", null).show(); });
            }
        }, "updates").start();
    }

    /** By itself it speaks of each version once, and never over the settings or work in progress. */
    private void offer(boolean asked) {
        android.content.SharedPreferences p = L.prefs(this);
        String v = p.getString("updates.version", "0");
        boolean fresh = Updates.newer(v, version());
        if (Options.REPO.isEmpty() || isFinishing() || !asked && (!fresh || !shown || !hasWindowFocus() || steam.busy() || settings != null || !p.getBoolean("updates", true) || v.equals(p.getString("updates.told", "")))) return;
        Box d = new Box();
        if (fresh) {
            p.edit().putString("updates.told", v).apply();
            d.setTitle("There is a new version, " + v)
                    .setMessage("You have " + version() + ". The new one can be downloaded from the app's page. Install it over this one to keep the saves and the game.")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Open the page", (x, w) -> {
                        try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Updates.page(Options.REPO)))); }
                        catch (android.content.ActivityNotFoundException e) { status(Updates.page(Options.REPO)); }
                    });
        } else d.setTitle("No updates").setMessage("You have the latest version, " + version() + ".").setNegativeButton("Close", null);
        d.show();
    }

    private void licences() {
        String s;
        try (java.io.InputStream i = getAssets().open("licences.txt")) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            s = o.toString("UTF-8");
        } catch (java.io.IOException e) { status(e.toString()); return; }
        android.widget.ListView list = new android.widget.ListView(this);    // long: only what is on the screen is laid out
        list.setDivider(null);
        list.setPadding(dp(24), dp(4), dp(24), 0);
        list.setAdapter(new android.widget.ArrayAdapter<String>(this, 0, s.split("\n\n+")) {
            @Override public View getView(int at, View old, android.view.ViewGroup in) {
                TextView t = old != null ? (TextView) old : new TextView(MainActivity.this);
                String p = getItem(at);
                boolean head = p.startsWith("======== ");
                t.setText(head ? p.substring(9) : p);
                t.setTextSize(head ? 17 : 13);
                t.setTextColor(head ? CREAM : 0xFFB8C4C8);
                t.setPadding(0, dp(head ? 18 : 4), 0, dp(4));
                return t;
            }
        });
        new Box().setTitle("Licences of the libraries").setView(list).setNegativeButton("Close", null).show();
    }

    private void askEngine() {
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(dp(24), dp(4), dp(24), 0);
        android.app.AlertDialog[] open = new android.app.AlertDialog[1];
        button(all, "Choose the libyoyo.a file", () -> {
            open[0].dismiss();
            try { startActivityForResult(new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload")), 1); }
            catch (android.content.ActivityNotFoundException e) { status("This device has no app for choosing files."); }
        });
        button(all, "Read GameMaker's terms", () -> {
            try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Engine.TERMS))); }
            catch (android.content.ActivityNotFoundException e) { status(Engine.TERMS); }
        });
        open[0] = new Box().setTitle("The GameMaker engine")
                .setMessage("The game runs on the GameMaker engine. It belongs to its owners, so it is not part of this app.\n\n1. On a computer install the free GameMaker and in it the runtime "
                        + Engine.VERSION + " with Android support.\n2. Find the libyoyo.a file for arm64-v8a (19.6 MB) and copy it to this device. Look in the folder:\n" + Engine.WHERE
                        + "\n3. Choose it here.")
                .setView(all).setNegativeButton("Cancel", null).show();
    }

    @Override protected void onActivityResult(int code, int result, android.content.Intent i) {
        super.onActivityResult(code, result, i);
        if (code == 1 && result == RESULT_OK && i != null && i.getData() != null) { android.net.Uri u = i.getData(); steam.start(() -> builder.engine.from(u)); idle(); }
    }

    /** The save the game wrote last: which one, how far, when. */
    private String lastSave() {
        java.io.File[] l = getFilesDir().listFiles((d, n) -> n.matches("(?i)islets\\d+\\.sav"));
        java.io.File f = null;
        if (l != null) for (java.io.File x : l) if (f == null || x.lastModified() > f.lastModified()) f = x;
        if (f == null) return "No saves on this device yet";
        String about = null;
        try { about = Cloud.about(java.nio.file.Files.readAllBytes(f.toPath())); } catch (java.io.IOException ignored) { }
        return "Slot " + f.getName().replaceAll("\\D", "") + (about == null ? "" : ": " + about) + ", "
                + new java.text.SimpleDateFormat("d MMMM, HH:mm", java.util.Locale.ENGLISH).format(new java.util.Date(f.lastModified()));
    }

    private void openSettings() {
        if (settings != null || steam.busy()) return;
        settings = new Settings();
        root.addView(settings, new android.widget.FrameLayout.LayoutParams(-1, -1));
        row.setVisibility(View.INVISIBLE);                       // the gamepad must not reach what is underneath
        settings.first.requestFocus();
    }

    private void closeSettings() {
        if (settings == null) return;
        root.removeView(settings);
        settings = null;
        row.setVisibility(View.VISIBLE);
        options.requestFocus();
        idle();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { if (settings != null) closeSettings(); else super.onBackPressed(); }

    private void ask(String title, String more, String yes, Runnable r) {
        new Box().setTitle(title).setMessage(more)
                .setNegativeButton("Cancel", null).setPositiveButton(yes, (x, w) -> { closeSettings(); r.run(); idle(); }).show();
    }

    /** What is changed once and rarely: switches first, then what takes minutes or signs out. */
    private final class Settings extends android.widget.ScrollView {
        private final LinearLayout list = new LinearLayout(MainActivity.this);
        private View first;

        Settings() {
            super(MainActivity.this);
            setBackgroundColor(0x99000608);                      // the sky stays visible behind
            setFillViewport(true);
            setClickable(true);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(dp(110), dp(24), dp(110), dp(24));
            addView(list, new LayoutParams(-1, -2));
            TextView t = new TextView(MainActivity.this);
            t.setText("Settings");
            t.setTextSize(24);
            t.setTypeface(android.graphics.Typeface.SERIF);
            t.setTextColor(CREAM);
            t.setPadding(dp(12), 0, 0, dp(8));
            list.addView(t);

            first = flag("Start the game at once", "When this app is opened. Leave the game to come back here.", "auto", false);
            flag("Check the cloud before playing", "Warns when Steam has a newer save. Replaces and sends nothing by itself.", "check", true);
            if (!Options.REPO.isEmpty()) flag("Check for updates", "Asks GitHub once a day about a new version. Downloads nothing by itself.", "updates", true);
            flag("Hours in Steam", "Steam counts the time while you play. Friends may see you in the game.", "hours", true);
            java.io.File pad = ScreenPad.flag(MainActivity.this);
            android.widget.Switch touch = toggle(pad.exists());
            line("On-screen controls", "For a phone without a gamepad. Disappears once a real button is pressed.", touch, () -> {
                try { if (pad.exists()) pad.delete(); else pad.createNewFile(); } catch (java.io.IOException e) { Journal.add("pad.on: " + e); }
                touch.setChecked(pad.exists());
            });
            java.io.File letters = ScreenPad.xbox(MainActivity.this);
            android.widget.Switch xbox = toggle(letters.exists());
            line("Xbox buttons", "A at the bottom, B on the right, in the game and on the screen. Off: Nintendo, B at the bottom.", xbox, () -> {
                try { if (letters.exists()) letters.delete(); else letters.createNewFile(); } catch (java.io.IOException e) { Journal.add("xbox.on: " + e); }
                xbox.setChecked(letters.exists());
            });
            java.io.File none = gmport.BottomScreen.off(MainActivity.this);
            android.widget.Switch map = toggle(!none.exists());
            line("Map on the second screen", "The island's map and your stats while you play. For devices with two screens.", map, () -> {
                try { if (none.exists()) none.delete(); else none.createNewFile(); } catch (java.io.IOException e) { Journal.add("bottom.off: " + e); }
                map.setChecked(!none.exists());
            });
            java.io.File numbers = Stats.flag(MainActivity.this);
            android.widget.Switch perf = toggle(numbers.exists());
            line("Performance numbers", "A line at the top of the game: FPS, frame time, processor, battery.", perf, () -> {
                try { if (numbers.exists()) numbers.delete(); else numbers.createNewFile(); } catch (java.io.IOException e) { Journal.add("stats.on: " + e); }
                perf.setChecked(numbers.exists());
            });

            View rule = new View(MainActivity.this);
            rule.setBackgroundColor(0x40FFE3B5);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(1));
            p.setMargins(dp(12), dp(12), dp(12), dp(6));
            list.addView(rule, p);
            LinearLayout rare = new LinearLayout(MainActivity.this);
            list.addView(rare, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout more = new LinearLayout(MainActivity.this);   // five buttons do not fit in one row
            list.addView(more, new LinearLayout.LayoutParams(-1, -2));
            long spare = builder.spare();
            if (spare > 0) small(rare, "Free up " + spare + " MB", () -> ask("Remove the leftovers?",
                    "The files of the Windows version and the tools are no longer needed to play. Saves and the engine are kept. If the game has to be prepared again, its files will be downloaded from Steam once more.",
                    "Remove", () -> { closeSettings(); steam.start(() -> status("Freed " + builder.free() + " MB.")); idle(); }));
            if (steam.downloaded()) small(rare, builder.ready() ? "Prepare the game again" : "Prepare the game", () -> ask("Prepare the game?",
                    "It takes a few minutes and the device gets warm. Saves are kept.", "Prepare", () -> { if (builder.engine.ready()) steam.start(builder::run); else askEngine(); }));
            if (steam.signedIn()) {
                small(rare, steam.downloaded() ? "Check the game's files" : "Download the game", () -> { closeSettings(); if (builder.engine.ready()) steam.download(); else askEngine(); idle(); });
                small(more, "Forget the Steam sign-in", () -> ask("Forget the Steam sign-in?",
                        "The game and saves are kept. The cloud, downloading the game and counting hours will need a new sign-in.", "Forget", () -> { steam.signOut();
                            status("The sign-in was removed from this device. You can also revoke access in Steam Guard on your phone."); }));
            }
            small(more, "About", MainActivity.this::about);
            LinearLayout end = new LinearLayout(MainActivity.this);
            end.setGravity(Gravity.END);
            list.addView(end, new LinearLayout.LayoutParams(-1, -2));
            end.setPadding(0, 0, dp(12), 0);
            small(end, "Back", MainActivity.this::closeSettings);
        }

        private void small(LinearLayout to, String s, Runnable r) {
            Button b = button(to, s, r);
            b.setTextSize(15);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.setMargins(dp(12), dp(8), 0, 0);
            b.setLayoutParams(p);
        }

        private android.widget.Switch toggle(boolean on) {
            android.widget.Switch w = new android.widget.Switch(MainActivity.this);
            w.setChecked(on);
            w.setClickable(false);                               // the whole line is the button
            w.setFocusable(false);
            w.setThumbDrawable(states(knob(0xFFFFB45A, CREAM), knob(0xFF4A5558, 0xFF8C9A9E)));
            w.setTrackDrawable(states(frame(0x59FFB45A, CREAM), frame(0x59000A0C, 0x59FFE3B5)));
            w.setSwitchMinWidth(dp(56));
            w.setShowText(false);
            return w;
        }

        private android.graphics.drawable.Drawable states(android.graphics.drawable.Drawable on, android.graphics.drawable.Drawable off) {
            android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
            d.addState(new int[] {android.R.attr.state_checked}, on);
            d.addState(new int[0], off);
            return d;
        }
        private android.graphics.drawable.Drawable knob(int fill, int edge) {
            android.graphics.drawable.GradientDrawable g = (android.graphics.drawable.GradientDrawable) frame(fill, edge);
            g.setSize(dp(26), dp(26));
            return g;
        }

        private View flag(String name, String more, String key, boolean normal) {
            android.content.SharedPreferences p = L.prefs(MainActivity.this);
            android.widget.Switch w = toggle(p.getBoolean(key, normal));
            return line(name, more, w, () -> { w.setChecked(!w.isChecked()); p.edit().putBoolean(key, w.isChecked()).apply(); });
        }

        private View line(String name, String more, View end, Runnable r) {
            LinearLayout l = new LinearLayout(MainActivity.this), words = new LinearLayout(MainActivity.this);
            l.setGravity(Gravity.CENTER_VERTICAL);
            l.setPadding(dp(12), dp(6), dp(12), dp(6));
            words.setOrientation(LinearLayout.VERTICAL);
            TextView a = new TextView(MainActivity.this), b = new TextView(MainActivity.this);
            a.setText(name); a.setTextSize(17); a.setTypeface(android.graphics.Typeface.SERIF); a.setTextColor(CREAM);
            b.setText(more); b.setTextSize(13); b.setTextColor(0xFF90A4AE);
            words.addView(a); words.addView(b);
            l.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            l.addView(end);
            android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
            d.addState(new int[] {android.R.attr.state_pressed}, frame(0x66FFB45A, CREAM));
            d.addState(new int[] {android.R.attr.state_focused}, frame(0x33FFB45A, CREAM));
            d.addState(new int[0], new android.graphics.drawable.ColorDrawable(0));
            l.setBackground(d);
            l.setFocusable(true);
            l.setOnClickListener(v -> r.run());
            list.addView(l, new LinearLayout.LayoutParams(-1, -2));
            return l;
        }
    }

    @Override protected void onDestroy() { steam.cancel(); builder.cancel(); super.onDestroy(); }

    @Override public void status(String s) { Journal.add(s); runOnUiThread(() -> { text.setText(s); detail = ""; if (second != null) second.head(s, lastSave()); }); }

    @Override public void step(int n, int of, String s) {
        Journal.add(n + "/" + of + " " + s);
        runOnUiThread(() -> {
            text.setText(String.format("Step %d of %d. %s", n, of, s));
            detail = "";
            since = android.os.SystemClock.elapsedRealtime();
            part = -1;
            bar.setIndeterminate(true);
            bar.setVisibility(View.VISIBLE);
            tick();
        });
    }

    @Override public void detail(String s) { runOnUiThread(() -> detail = s); }

    private static String time(long s) {
        return s < 60 ? s + " s" : s / 60 + " min " + s % 60 + " s";
    }

    /** Percent, time spent on this step and a guess at what is left, once a second while busy. */
    private final Runnable ticker = this::tick;
    private void tick() {
        info.removeCallbacks(ticker);
        boolean on = steam.busy() && since != 0;
        info.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) return;
        long t = (android.os.SystemClock.elapsedRealtime() - since) / 1000;
        StringBuilder b = new StringBuilder();
        if (part >= 0) b.append((int) (part * 100)).append("%  ·  ");
        if (!detail.isEmpty()) b.append(detail).append("  ·  ");
        b.append("elapsed ").append(time(t));
        if (part > 0.03f && part < 1 && t > 4) b.append("  ·  about ").append(time((long) (t * (1 - part) / part))).append(" left");
        info.setText(b);
        info.postDelayed(ticker, 1000);
    }

    /** New lines come in bursts, so the text is redrawn at most five times a second. */
    private void showLog() {
        runOnUiThread(() -> {
            if (logDue || log == null) return;
            logDue = true;
            log.postDelayed(() -> { logDue = false; String s = Journal.text(); log.setText(s); logs.post(() -> logs.scrollTo(0, log.getHeight())); if (second != null) second.write(s); }, 200);
        });
    }

    @Override public void idle() {
        runOnUiThread(() -> {
            boolean b = steam.busy(), s = steam.signedIn();
            boolean ready = builder.ready();
            columns.setVisibility(b ? View.GONE : View.VISIBLE);
            main.setVisibility(b ? View.GONE : View.VISIBLE);
            main.setText(ready ? "Play" : !builder.engine.ready() ? "Add the GameMaker engine" : steam.downloaded() ? "Prepare the game for this device"
                    : s ? "Download Islets" : "Sign in to Steam with a QR code");
            cloud.setText(s ? "Cloud saves" : "Sign in to Steam");
            cloud.setVisibility(s || ready ? View.VISIBLE : View.INVISIBLE);   // else the main button signs in
            String last = lastSave();
            saved.setText(last);
            if (second != null) second.head(text.getText(), last);
            stop.setVisibility(b ? View.VISIBLE : View.GONE);
            if (settings == null && (b != worked || getCurrentFocus() == null)) (b ? stop : main).requestFocus();
            worked = b;
        });
    }

    /** Nothing changes until a button is pressed here; what is replaced is kept and can be brought back. */
    @Override public void cloud(Cloud.Found f) {
        runOnUiThread(() -> {
            java.io.File last = Saves.last(getFilesDir());
            boolean some = f != null && !f.other.isEmpty();
            boolean send = f != null && !f.own.isEmpty();
            if (isFinishing() || !some && !send && last == null) return;
            String more = f == null ? "The cloud cannot be reached now. The previous save can be brought back without it."
                    : f.text + "\n\n" + (!some && !send ? "The cloud and this device are the same."
                    : "Whatever is replaced is kept as a copy on this device.");
            Box d = new Box();
            d
                    .setTitle("Cloud saves").setMessage(more)
                    .setNegativeButton("Close", null);
            LinearLayout all = new LinearLayout(this);
            all.setOrientation(LinearLayout.VERTICAL);
            all.setPadding(dp(24), dp(4), dp(24), 0);
            d.setView(all);
            android.app.AlertDialog[] open = new android.app.AlertDialog[1];
            if (send) button(all, "To the cloud", () -> { open[0].dismiss(); confirm(f); });
            if (some) button(all, "From the cloud", () -> { open[0].dismiss(); take(f); });
            if (last != null) button(all, "Bring back this device's previous one", () -> { open[0].dismiss(); swap(() -> Saves.undo(getFilesDir()),
                    "The previous save is back."); });
            open[0] = d.show();
        });
    }

    /** Sending changes what every computer with this Steam account will load, so it is asked about separately. */
    private void confirm(Cloud.Found f) {
        new Box()
                .setTitle("Replace the save in Steam?")
                .setMessage(f.text + "\n\n" + "The save on this device goes to the cloud, and computers with your Steam will take it. The game should be closed there. The cloud's present one is kept as a copy on this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send", (x, w) -> { steam.send(f, this::endGame); idle(); })
                .show();
    }

    private boolean shown;
    @Override protected void onResume() { super.onResume(); shown = true; twoScreens(true); idle(); updates(false); left.postDelayed(() -> offer(false), 800); }
    @Override protected void onPause() { shown = false; twoScreens(false); super.onPause(); }   // the game draws its map there

    /** The journal on the second screen: never takes the focus, so the buttons stay with the first one. */
    private final class Second extends android.app.Presentation {
        private TextView lines, state, save;
        private android.widget.ScrollView all;
        Second(android.view.Display d) { super(MainActivity.this, d); }

        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            android.view.Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
            float px = getResources().getDisplayMetrics().density;
            int m = Math.round(20 * px), n = Math.round(12 * px);
            lines = new TextView(getContext());
            lines.setTextSize(13);
            lines.setTextColor(0xFFB0BEC5);
            lines.setTypeface(android.graphics.Typeface.MONOSPACE);
            all = new android.widget.ScrollView(getContext());
            all.setBackground(frame(0x8C000608, 0x33FFE3B5));
            all.setPadding(n, n, n, n);
            all.addView(lines);
            android.widget.FrameLayout f = new android.widget.FrameLayout(getContext());
            f.addView(new Look.Sky(getContext()), new android.widget.FrameLayout.LayoutParams(-1, -1));
            android.widget.FrameLayout.LayoutParams p = new android.widget.FrameLayout.LayoutParams(-1, -1);
            p.setMargins(m, m, m, m);
            LinearLayout l = new LinearLayout(getContext());
            l.setOrientation(LinearLayout.VERTICAL);
            state = new TextView(getContext());
            state.setTextSize(20);
            state.setTypeface(android.graphics.Typeface.SERIF);
            state.setTextColor(CREAM);
            save = new TextView(getContext());
            save.setTextSize(15);
            save.setTextColor(0xFFB0BEC5);
            save.setPadding(0, n / 3, 0, n);
            l.addView(state);
            l.addView(save);
            l.addView(all, new LinearLayout.LayoutParams(-1, 0, 1));
            f.addView(l, p);
            setContentView(f);
            w.setLayout(-1, -1);
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c == null) return;
            c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(android.view.WindowInsets.Type.systemBars());
        }

        void head(CharSequence s, String last) { state.setText(s); save.setText(last); }
        void write(String s) { lines.setText(s); all.post(() -> all.scrollTo(0, lines.getHeight())); }
    }

    private int tries;
    private final Runnable again = this::openSecond;

    private void twoScreens(boolean on) {
        left.removeCallbacks(again);
        Second old = second;
        second = null;
        if (old != null) { old.setOnDismissListener(null); old.dismiss(); }
        tries = 0;
        if (on) { openSecond(); showLog(); }
    }

    /** Android allows one such window on a screen and takes its time to remove the last one, or the game's, so this is tried for a while. */
    private void openSecond() {
        if (!shown || second != null) return;
        android.view.Display to = null;
        int own = getWindowManager().getDefaultDisplay().getDisplayId();
        for (android.view.Display d : getSystemService(android.hardware.display.DisplayManager.class).getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION))
            if (to == null && d.getDisplayId() != own) to = d;
        if (to != null) try {
            Second n = new Second(to);
            n.show();
            n.setOnDismissListener(x -> { if (second == n) { second = null; arrange(); } });   // the screen has gone
            second = n;
            n.write(Journal.text());
            n.head(text.getText(), lastSave());
        } catch (RuntimeException e) {
            if (++tries < 40) { left.postDelayed(again, 250); return; }
            android.util.Log.w("islets", "second screen", e);
        }
        arrange();
    }

    private void arrange() {
        boolean two = second != null;
        logs.setVisibility(two || code.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        left.setLayoutParams(two ? new LinearLayout.LayoutParams(code.getVisibility() == View.VISIBLE ? getResources().getDisplayMetrics().widthPixels / 2 : Math.min(dp(680), getResources().getDisplayMetrics().widthPixels - dp(80)), -2) : new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void launch() {                                      // not when the user has gone elsewhere meanwhile
        runOnUiThread(() -> { if (!shown) return; twoScreens(false); startActivity(new android.content.Intent().setClass(this, gmport.GameActivity.class)); });
    }

    @Override public void newer(Cloud.Found f, boolean both) {
        runOnUiThread(() -> {
            if (isFinishing()) return;
            boolean some = f != null && !f.other.isEmpty();
            LinearLayout all = new LinearLayout(this);
            all.setOrientation(LinearLayout.VERTICAL);
            all.setPadding(dp(24), dp(4), dp(24), 0);
            android.app.AlertDialog[] open = new android.app.AlertDialog[1];
            if (some) button(all, "Take the cloud's", () -> { open[0].dismiss(); take(f); });
            button(all, "Play with this device's", () -> { open[0].dismiss(); launch(); });
            open[0] = new Box()
                    .setTitle(both ? "The cloud has a different save" : "The cloud has a newer save")
                    .setMessage((f == null ? "It could not be downloaded now." : f.text) + "\n\n"
                            + (both ? "It seems you played both here and on another device. Only one of the two can go on, so choose."
                                    : "It seems you last played on another device.")
                            + (some ? " If you take the cloud's, this device's save is kept as a copy." : ""))
                    .setView(all).setNegativeButton("Close", null).show();
        });
    }

    private void take(Cloud.Found f) {
        swap(() -> {
            Saves.put(getFilesDir(), f.other);
            for (java.util.Map.Entry<String, byte[]> s : f.other.entrySet()) Base.same(getFilesDir(), s.getKey(), Base.sum(s.getValue()));
        }, "The cloud save is in place. The previous one is kept as a backup.");
    }

    private void swap(Steam.Job j, String done) {
        steam.start(() -> { endGame(); j.run(); status(done); });
        idle();
    }

    /** This screen is only shown after the game's own is closed, but its process may linger and write a save later. */
    private void endGame() throws Exception {
        android.app.ActivityManager m = getSystemService(android.app.ActivityManager.class);
        for (int i = 0; i < 20; i++) {
            boolean left = false;
            for (android.app.ActivityManager.RunningAppProcessInfo p : m.getRunningAppProcesses())
                if (p.processName.equals(getPackageName() + ":game")) { left = true; if (i == 0) Journal.add("closing what is left of the game"); android.os.Process.killProcess(p.pid); }
            if (!left) return;
            Thread.sleep(100);
        }
        throw new java.io.IOException("the game is still running, close it");
    }

    @Override public void progress(float v) {
        runOnUiThread(() -> { part = v; if (v < 0) since = 0; bar.setIndeterminate(false); bar.setVisibility(v < 0 ? View.GONE : View.VISIBLE); bar.setProgress(Math.round(Math.max(0, v) * 1000)); });
    }

    @Override public void qr(String address) {
        Bitmap b = null;
        if (address != null) try {
            int n = dp(300);
            BitMatrix m = new QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, n, n);
            int[] px = new int[n * n];
            for (int i = 0; i < px.length; i++) px[i] = m.get(i % n, i / n) ? Color.BLACK : Color.WHITE;
            b = Bitmap.createBitmap(px, n, n, Bitmap.Config.RGB_565);
        } catch (Exception e) { status("Could not draw the code"); }
        Bitmap show = b;
        runOnUiThread(() -> { code.setImageBitmap(show); code.setVisibility(show == null ? View.GONE : View.VISIBLE); arrange(); });
    }
}