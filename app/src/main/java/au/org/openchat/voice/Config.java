package au.org.openchat.voice;

import org.json.JSONException;
import org.json.JSONObject;

final class Config {
    static final String DEFAULT_CHAT = "mistralai/mistral-large-2512";
    static final String DEFAULT_STT = "openai/whisper-large-v3-turbo";
    static final String DEFAULT_TTS = "google/gemini-3.8-flash-lite-tts";
    static final String DEFAULT_FORMAT = "pcm";
    static final String DEFAULT_VOICE = "Kore";
    static final int DEFAULT_RATE = 24000;
    static final int DEFAULT_PAUSE = 1300;
    static final String DEFAULT_PROMPT = "You are a helpful assistant.";
    static final int DEFAULT_SUMMARY_THRESHOLD = 25;
    static final int DEFAULT_KEEP_RECENT = 10;
    static final String DEFAULT_SUMMARY_PROMPT =
            "Summarize the previous conversation below. Preserve relevant facts, decisions, names, "
            + "preferences and unresolved questions. Return only a concise factual summary.";

    final String chatModel, chatRoute, sttModel, language, ttsModel, ttsRoute, voice, instructions,
            audioFormat, systemPrompt, summaryPrompt;
    final int pcmRate, pauseMs, summaryThreshold, keepRecent;
    final boolean speakReplies, autoSummarize;

    Config(JSONObject data) {
        chatModel = data.optString("chatModel", DEFAULT_CHAT);
        chatRoute = data.optString("chatRoute", "");
        sttModel = data.optString("sttModel", DEFAULT_STT);
        language = data.optString("language", "");
        ttsModel = data.optString("ttsModel", DEFAULT_TTS);
        ttsRoute = data.optString("ttsRoute", "");
        voice = data.optString("voice", DEFAULT_VOICE);
        instructions = data.optString("instructions", "");
        audioFormat = data.optString("audioFormat", DEFAULT_FORMAT);
        pcmRate = data.optInt("pcmRate", DEFAULT_RATE);
        pauseMs = data.optInt("pauseMs", DEFAULT_PAUSE);
        speakReplies = data.optBoolean("speakReplies", true);
        systemPrompt = data.optString("systemPrompt", DEFAULT_PROMPT);
        autoSummarize = data.optBoolean("autoSummarize", true);
        summaryPrompt = data.optString("summaryPrompt", "").trim();
        summaryThreshold = Math.max(1, data.optInt("summaryThreshold", DEFAULT_SUMMARY_THRESHOLD));
        keepRecent = Math.max(0, Math.min(summaryThreshold, data.optInt("keepRecent", DEFAULT_KEEP_RECENT)));
    }

    String summaryInstruction() { return summaryPrompt.isEmpty() ? DEFAULT_SUMMARY_PROMPT : summaryPrompt; }

    String prompt(boolean speaking) {
        if (!speaking) return systemPrompt;
        return (systemPrompt + "\n\nThis is a spoken conversation. Keep replies short and natural when appropriate. "
                + "Use speakable prose and avoid elaborate Markdown.").trim();
    }

    static Config parse(String raw) {
        try {
            return new Config(new JSONObject(raw));
        } catch (JSONException ignored) {
            return new Config(new JSONObject());
        }
    }
}
