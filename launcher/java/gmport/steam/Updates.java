package gmport.steam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks GitHub which release of this app is the latest. Nothing about the user or the device is sent, and nothing is
 * downloaded or installed: the app only offers to open the page of releases, whose address is its own, not the answer's.
 */
final class Updates {
    private static final Pattern TAG = Pattern.compile("\"tag_name\"\\s*:\\s*\"v?([0-9]{1,6}(?:\\.[0-9]{1,6}){0,3})\"");

    static String page(String repo) { return "https://github.com/" + repo + "/releases/latest"; }

    /** The number of the latest release. */
    static String latest(String repo) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + "/releases/latest").openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "Islets-Recomp");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (c.getResponseCode() != 200) throw new IOException("GitHub: " + c.getResponseCode());
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (InputStream i = c.getInputStream()) {
                byte[] b = new byte[1 << 14];
                for (int n; o.size() < 1 << 20 && (n = i.read(b)) > 0; ) o.write(b, 0, n);
            }
            return tag(o.toString("UTF-8"));
        } finally { c.disconnect(); }
    }

    static String tag(String json) throws IOException {
        Matcher m = TAG.matcher(json);
        if (!m.find()) throw new IOException("GitHub: no version in the answer");
        return m.group(1);
    }

    static boolean newer(String there, String here) {
        String[] a = there.split("\\."), b = here.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? Integer.parseInt(a[i]) : 0, y = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    /** For trying it on the PC: a repository that has releases. */
    public static void main(String[] a) throws Exception {
        boolean good = newer("0.3", "0.2") && newer("0.10", "0.9") && newer("1", "0.9.9") && newer("0.2.1", "0.2") && !newer("0.2", "0.2") && !newer("0.2.0", "0.2") && !newer("0.1.9", "0.2")
                && tag("{\"a\":1,\"tag_name\": \"v0.3\",\"b\":2}").equals("0.3");
        for (String s : new String[] {"{}", "{\"tag_name\":\"nightly\"}", "{\"tag_name\":\"v1.2-beta\"}"}) try { tag(s); good = false; } catch (IOException e) { }
        String real = latest(a[0]);
        boolean missing = false;
        try { latest(a[0] + "-there-is-no-such"); } catch (IOException e) { missing = e.getMessage().contains("404"); }
        System.out.println((good && missing ? "ALL GOOD" : "BAD") + ", latest of " + a[0] + ": " + real);
        if (!good || !missing) System.exit(1);
    }
}
