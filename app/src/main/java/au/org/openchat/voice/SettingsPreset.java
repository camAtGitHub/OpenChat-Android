package au.org.openchat.voice;

import org.json.JSONException;
import org.json.JSONObject;

final class SettingsPreset {
    static final int SLOT_COUNT = 10;

    final String name;
    final JSONObject settings;

    SettingsPreset(String name, JSONObject settings) {
        this.name = name;
        this.settings = settings;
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
