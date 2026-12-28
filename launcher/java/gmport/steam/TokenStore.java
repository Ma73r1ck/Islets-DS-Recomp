package gmport.steam;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Steam's sign-in token, encrypted with a key that never leaves the device's key store. */
final class TokenStore {
    private static final String ALIAS = "islets";
    private final SharedPreferences p;

    TokenStore(Context c) { p = c.getSharedPreferences("signin", Context.MODE_PRIVATE); }

    boolean has() { return p.contains("a") && p.contains("t"); }

    void save(String account, String token) throws Exception {
        p.edit().putString("a", seal(account)).putString("t", seal(token)).commit();
    }

    /** {account, refresh token} */
    String[] load() throws Exception { return new String[] {open(p.getString("a", "")), open(p.getString("t", ""))}; }

    void clear() {
        p.edit().clear().commit();
        try { store().deleteEntry(ALIAS); } catch (Exception ignored) { }
    }

    private static KeyStore store() throws Exception {
        KeyStore k = KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        return k;
    }

    private static SecretKey key() throws Exception {
        KeyStore k = store();
        if (!k.containsAlias(ALIAS)) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            g.generateKey();
        }
        return (SecretKey) k.getKey(ALIAS, null);
    }

    private static String seal(String s) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV(), e = c.doFinal(s.getBytes(StandardCharsets.UTF_8)), out = new byte[12 + e.length];
        System.arraycopy(iv, 0, out, 0, 12);
        System.arraycopy(e, 0, out, 12, e.length);
        return Base64.encodeToString(out, Base64.NO_WRAP);
    }

    private static String open(String s) throws Exception {
        byte[] b = Base64.decode(s, Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, b, 0, 12));
        return new String(c.doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
    }
}