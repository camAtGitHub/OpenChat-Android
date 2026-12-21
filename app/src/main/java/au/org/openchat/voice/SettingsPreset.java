package au.org.openchat.voice;

import org.json.JSONException;
import org.json.JSONObject;

final class SettingsPreset {
    static final int SLOT_COUNT = 10;

    // Explicit allowlist also drops capture settings embedded in pre-1.2 slots.
    private static final String[] SLOT_FIELDS = {
        "chatModel", "chatRoute", "systemPrompt", "temperatureTenths", "sttModel", "language",
        "ttsModel", "ttsRoute", "voice", "instructions", "audioFormat", "pcmRate", "speakReplies",
        "autoSummarize", "summaryPrompt", "summaryThreshold", "keepRecent"
    };

    final String name;
    final JSONObject settings;

    SettingsPreset(String name, JSONObject settings) throws JSONException {
        this.name = name;
        this.settings = new JSONObject(settings, SLOT_FIELDS);
    }

    JSONObject applyTo(JSONObject current) throws JSONException {
        JSONObject merged = new JSONObject(current.toString());
        // Removing absent fields restores model defaults when loading older slots.
        for (String key : SLOT_FIELDS) merged.put(key, settings.opt(key));
        return merged;
    }

    static String preferenceKey(int slot) {
        if (slot < 1 || slot > SLOT_COUNT) throw new IllegalArgumentException("Invalid preset slot.");
        return "settings_preset_" + slot;
    }

    String encode() throws JSONException {
        return new JSONObject().put("name", name).put("settings", settings).toString();
    }

    static SettingsPreset decode(String raw) throws JSONException {
        JSONObject data = new JSONObject(raw);
        return new SettingsPreset(data.getString("name"), data.getJSONObject("settings"));
    }
}
