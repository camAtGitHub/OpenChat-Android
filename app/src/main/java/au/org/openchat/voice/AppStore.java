package au.org.openchat.voice;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import org.json.JSONException;
import org.json.JSONObject;

final class AppStore {
    private static final String KEY_ALIAS = "openchat-voice-api-key";
    private final SharedPreferences prefs;

    AppStore(Context context) {
        prefs = context.getSharedPreferences("openchat", Context.MODE_PRIVATE);
    }

    Config config() { return Config.parse(prefs.getString("config", "{}")); }

    Conversation conversation() {
        return Conversation.parse(prefs.getString("conversation", "{}"));
    }

    void saveConversation(Conversation conversation) {
        prefs.edit().putString("conversation", conversation.encode()).apply();
    }

    String apiKey() throws Exception {
        return decryptApiKey(prefs.getString("encrypted_key", ""));
    }

    void saveSettings(JSONObject config, String apiKey) throws Exception {
        String encryptedKey = encryptApiKey(apiKey);
        SharedPreferences.Editor editor = prefs.edit().putString("config", config.toString());
        if (encryptedKey.isEmpty()) editor.remove("encrypted_key");
        else editor.putString("encrypted_key", encryptedKey);
        if (!editor.commit()) throw new IllegalStateException("Couldn't save your settings.");
    }

    SettingsPreset preset(int slot) throws JSONException {
        String stored = prefs.getString(SettingsPreset.preferenceKey(slot), "");
        return stored.isEmpty() ? null : SettingsPreset.decode(stored);
    }

    void savePreset(int slot, String name, JSONObject settings) throws JSONException {
        String preferenceKey = SettingsPreset.preferenceKey(slot);
        SettingsPreset preset = new SettingsPreset(name, settings);
        if (!prefs.edit().putString(preferenceKey, preset.encode()).commit()) {
            throw new IllegalStateException("Couldn't save the preset.");
        }
    }

    Config activatePreset(SettingsPreset preset) throws JSONException {
        JSONObject merged = preset.applyTo(new JSONObject(prefs.getString("config", "{}")));
        if (!prefs.edit().putString("config", merged.toString()).commit()) {
            throw new IllegalStateException("Couldn't apply the preset settings.");
        }
        return new Config(merged);
    }

    private static String decryptApiKey(String stored) throws Exception {
        if (stored.isEmpty()) return "";
        String[] values = stored.split(":", 2);
        if (values.length != 2) throw new GeneralSecurityException("Invalid saved key");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(false),
                new GCMParameterSpec(128, Base64.decode(values[0], Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(values[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    private static String encryptApiKey(String apiKey) throws Exception {
        if (apiKey.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(true));
        byte[] encrypted = cipher.doFinal(apiKey.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
    }

    private static SecretKey encryptionKey(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        SecretKey existing = (SecretKey) keys.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new GeneralSecurityException("Android Keystore key is unavailable.");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
