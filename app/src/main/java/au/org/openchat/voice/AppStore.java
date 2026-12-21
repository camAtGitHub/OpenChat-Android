package au.org.openchat.voice;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.Map;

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

    Backup snapshot(JSONObject settings, String token, String draft) throws Exception {
        // Don't silently omit a saved key if the device could not decrypt it at startup.
        if (token.isEmpty() && prefs.contains("encrypted_key")) apiKey();
        SettingsPreset[] slots = new SettingsPreset[SettingsPreset.SLOT_COUNT];
        for (int i = 0; i < slots.length; i++) slots[i] = preset(i + 1);
        return new Backup(settings, token, slots, conversation(), draft);
    }

    void restore(Backup backup) throws Exception {
        // Rewrap the portable key before touching preferences. The source device's
        // Keystore key is never needed here.
        String encrypted = encryptApiKey(backup.apiKey);
        Map<String, String> next = new LinkedHashMap<>();
        next.put("encrypted_key", encrypted.isEmpty() ? null : encrypted);
        next.put("config", backup.config.toString());
        next.put("conversation", backup.conversation.encode());
        for (int i = 0; i < backup.slots.length; i++) {
            SettingsPreset slot = backup.slots[i];
            next.put(SettingsPreset.preferenceKey(i + 1), slot == null ? null : slot.encode());
        }
        Map<String, String> previous = new LinkedHashMap<>();
        for (String key : next.keySet()) previous.put(key, prefs.getString(key, null));
        if (!commit(next)) {
            // A failed disk write can still update SharedPreferences' in-memory map.
            commit(previous);
            throw new IllegalStateException("Could not save restored settings.");
        }
    }

    private boolean commit(Map<String, String> entries) {
        SharedPreferences.Editor editor = prefs.edit();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            if (entry.getValue() == null) editor.remove(entry.getKey());
            else editor.putString(entry.getKey(), entry.getValue());
        }
        return editor.commit();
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
