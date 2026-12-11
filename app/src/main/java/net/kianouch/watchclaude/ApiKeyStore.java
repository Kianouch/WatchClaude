package net.kianouch.watchclaude;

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

/**
 * Clé API Anthropic, gardée sur la montre uniquement, chiffrée par une clé du coffre Android
 * (Android Keystore, non exportable). Elle n'est jamais dans le dépôt ni dans l'APK.
 */
final class ApiKeyStore {
    private static final String ALIAS = "watchclaude_api_key";
    private final SharedPreferences prefs;
    private final String PREF;

    ApiKeyStore(SharedPreferences prefs) {
        this(prefs, "api_key_enc");
    }

    /** Même coffre pour d'autres secrets (ex. jeton de la mémoire importée), sous un autre nom. */
    ApiKeyStore(SharedPreferences prefs, String prefName) {
        this.prefs = prefs;
        this.PREF = prefName;
    }

    boolean has() {
        return prefs.contains(PREF);
    }

    void save(String apiKey) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, secret());
        byte[] iv = c.getIV();
        byte[] enc = c.doFinal(apiKey.trim().getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[1 + iv.length + enc.length];
        all[0] = (byte) iv.length;
        System.arraycopy(iv, 0, all, 1, iv.length);
        System.arraycopy(enc, 0, all, 1 + iv.length, enc.length);
        prefs.edit().putString(PREF, Base64.encodeToString(all, Base64.NO_WRAP)).apply();
    }

    /** null si aucune clé (ou illisible). */
    String load() {
        String s = prefs.getString(PREF, null);
        if (s == null) return null;
        try {
            byte[] all = Base64.decode(s, Base64.NO_WRAP);
            int ivLen = all[0];
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, all, 1, ivLen));
            byte[] plain = c.doFinal(all, 1 + ivLen, all.length - 1 - ivLen);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    void clear() {
        prefs.edit().remove(PREF).apply();
    }

    /** Début et fin de la clé, pour vérifier laquelle est enregistrée sans l'afficher. */
    String hint() {
        String k = load();
        if (k == null || k.length() < 12) return "aucune";
        return k.substring(0, 7) + "…" + k.substring(k.length() - 4);
    }

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return g.generateKey();
    }
}
