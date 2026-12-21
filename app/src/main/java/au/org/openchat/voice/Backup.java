package au.org.openchat.voice;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Portable app state. No Android Keystore material, preference names or file paths. */
final class Backup {
    final JSONObject config;
    final String apiKey, draft;
    final SettingsPreset[] slots;
    final Conversation conversation;

    Backup(JSONObject config, String apiKey, SettingsPreset[] slots, Conversation conversation, String draft) {
        this.config = config;
        this.apiKey = apiKey;
        this.slots = slots;
        this.conversation = conversation;
        this.draft = draft;
    }

    int slotCount() {
        int count = 0;
        for (SettingsPreset slot : slots) if (slot != null) count++;
        return count;
    }

    String encode() throws JSONException {
        // Reject incomplete legacy records before creating an unusable file.
        validateConfig(config, true);
        require(slots.length == SettingsPreset.SLOT_COUNT);
        JSONArray presets = new JSONArray();
        for (SettingsPreset slot : slots) {
            if (slot != null) {
                require(!slot.name.trim().isEmpty());
                validateConfig(slot.settings, false);
            }
            presets.put(slot == null ? JSONObject.NULL : new JSONObject(slot.encode()));
        }
        JSONObject chat = new JSONObject(conversation.encode());
        validateMessages(chat.getJSONArray("transcript"), true);
        validateMessages(chat.getJSONArray("context"), false);
        return new JSONObject().put("settings", config).put("apiKey", apiKey)
                .put("slots", presets).put("conversation", chat)
                .put("draft", draft).toString();
    }

    static Backup decode(String raw) throws JSONException {
        JSONObject data = new JSONObject(raw);
        JSONObject config = data.getJSONObject("settings");
        validateConfig(config, true);
        String apiKey = string(data, "apiKey");
        require(!apiKey.matches("(?s).*\\s.*"));
        JSONArray items = data.getJSONArray("slots");
        require(items.length() == SettingsPreset.SLOT_COUNT);
        SettingsPreset[] slots = new SettingsPreset[items.length()];
        for (int i = 0; i < slots.length; i++) {
            if (items.isNull(i)) continue;
            JSONObject item = items.getJSONObject(i);
            String name = string(item, "name");
            require(!name.trim().isEmpty());
            JSONObject settings = item.getJSONObject("settings");
            validateConfig(settings, false);
            slots[i] = new SettingsPreset(name, settings);
        }
        JSONObject chat = data.getJSONObject("conversation");
        JSONArray transcript = chat.getJSONArray("transcript");
        require(transcript.length() <= Conversation.KEEP_VISIBLE);
        validateMessages(transcript, true);
        validateMessages(chat.getJSONArray("context"), false);
        string(chat, "summary");
        return new Backup(config, apiKey, slots, Conversation.parse(chat.toString()), string(data, "draft"));
    }

    private static void validateMessages(JSONArray messages, boolean visible) throws JSONException {
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.getJSONObject(i);
            String role = string(message, "role");
            require("user".equals(role) || "assistant".equals(role));
            string(message, "content");
            if (message.has("capsule")) {
                require(visible);
                string(message, "capsule");
            }
            require(message.length() == (message.has("capsule") ? 3 : 2));
        }
    }

    private static void validateConfig(JSONObject settings, boolean global) throws JSONException {
        for (String key : new String[]{"chatModel", "sttModel", "ttsModel"}) {
            require(string(settings, key).matches("[A-Za-z0-9._-]+/[A-Za-z0-9._:+-]+"));
        }
        for (String key : new String[]{"chatRoute", "systemPrompt", "ttsRoute", "voice",
                "instructions", "summaryPrompt"}) string(settings, key);
        require(string(settings, "language").matches("([a-z]{2})?"));
        require(string(settings, "audioFormat").matches("pcm|wav|mp3"));
        require(settings.opt("speakReplies") instanceof Boolean && settings.opt("autoSummarize") instanceof Boolean);
        range(settings, "pcmRate", 8000, 96000);
        int threshold = range(settings, "summaryThreshold", 1, Integer.MAX_VALUE);
        range(settings, "keepRecent", 0, threshold);
        // Presets saved before 1.2 had no temperature.
        if (global || settings.has("temperatureTenths")) range(settings, "temperatureTenths", -1, 20);
        if (global) {
            range(settings, "pauseMs", 300, 30000);
            range(settings, "sensitivity", 0, 100);
            range(settings, "limitSeconds", 1, Config.MAX_LIMIT);
            range(settings, "idleSeconds", 1, Config.MAX_IDLE);
            range(settings, "textPercent", 80, 150);
        }
    }

    private static String string(JSONObject data, String key) throws JSONException {
        require(data.opt(key) instanceof String);
        return data.getString(key);
    }

    private static int range(JSONObject data, String key, int min, int max) throws JSONException {
        Object n = data.opt(key);
        require(n instanceof Integer || n instanceof Long);
        long value = ((Number) n).longValue();
        require(value >= min && value <= max);
        return (int) value;
    }

    private static void require(boolean condition) throws JSONException {
        if (!condition) throw new JSONException("Invalid backup data");
    }
}
