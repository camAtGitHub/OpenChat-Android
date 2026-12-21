package au.org.openchat.voice;

import java.io.IOException;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Conversation {
    private static final int KEEP_VISIBLE = 100;

    private JSONArray transcript;
    private JSONArray context;
    private String summary;

    private Conversation(JSONArray transcript, JSONArray context, String summary) {
        this.transcript = transcript;
        this.context = context;
        this.summary = summary;
    }

    static Conversation parse(String raw) {
        try {
            JSONObject data = new JSONObject(raw);
            JSONArray transcript = data.optJSONArray("transcript");
            JSONArray context = data.optJSONArray("context");
            return new Conversation(transcript == null ? new JSONArray() : transcript,
                    context == null ? new JSONArray() : context, data.optString("summary", ""));
        } catch (JSONException ignored) {
            return empty();
        }
    }

    static Conversation empty() { return new Conversation(new JSONArray(), new JSONArray(), ""); }

    String encode() {
        try {
            return new JSONObject().put("transcript", transcript).put("context", context)
                    .put("summary", summary).toString();
        } catch (JSONException exception) {
            throw new IllegalStateException(exception);
        }
    }

    JSONArray transcript() { return transcript; }

    String latestReply() {
        JSONObject last = transcript.optJSONObject(transcript.length() - 1);
        return last == null ? "" : last.optString("content", "");
    }

    void saveTurn(Prepared prepared, String question, String reply) throws JSONException {
        JSONObject user = message("user", question);
        JSONObject assistant = message("assistant", reply);
        // Attach the capsule to the first turn using it. Metadata never goes to the model.
        JSONObject visibleUser = prepared.compacted
                ? message("user", question).put("capsule", prepared.summary) : user;
        transcript.put(visibleUser).put(assistant);
        if (transcript.length() > KEEP_VISIBLE) {
            transcript = slice(transcript, transcript.length() - KEEP_VISIBLE, transcript.length());
        }
        context = slice(prepared.recent, 0, prepared.recent.length()).put(user).put(assistant);
        summary = prepared.summary;
    }

    Prepared prepare(Router router, Router.RequestScope scope, Config config, String key, String question,
            boolean speaking) throws JSONException, IOException {
        JSONArray recent = context;
        String currentSummary = summary;
        if (config.autoSummarize && recent.length() > config.summaryThreshold) {
            int split = recent.length() - config.keepRecent;
            JSONObject history = new JSONObject().put("messages", slice(recent, 0, split));
            if (!currentSummary.isEmpty()) history.put("previous_summary", currentSummary);
            JSONArray older = new JSONArray().put(message("system", config.summaryInstruction()))
                    .put(message("user", "Summarize the conversation data below.\n" + history));
            try {
                currentSummary = router.chat(scope, key, config.chatModel, config.chatRoute, older,
                        false, config.temperatureTenths, null).trim();
                recent = slice(recent, split, recent.length());
            } catch (IOException | JSONException failure) {
                scope.check();
                // Preserve all context when compaction fails.
            }
        }
        JSONArray messages = new JSONArray();
        String prompt = config.prompt(speaking);
        if (!prompt.isEmpty()) messages.put(message("system", prompt));
        if (!currentSummary.isEmpty()) {
            messages.put(message("user", "[Previous conversation summary]\n" + currentSummary));
            JSONObject first = recent.optJSONObject(0);
            if (first == null || !"assistant".equals(first.optString("role"))) {
                messages.put(message("assistant", "Understood. I'll continue with the summarized context."));
            }
        }
        append(messages, recent);
        messages.put(message("user", question));
        return new Prepared(messages, recent, currentSummary, recent != context);
    }

    static JSONObject message(String role, String content) throws JSONException {
        return new JSONObject().put("role", role).put("content", content);
    }

    private static JSONArray slice(JSONArray array, int start, int end) {
        JSONArray result = new JSONArray();
        for (int index = start; index < end; index++) result.put(array.opt(index));
        return result;
    }

    private static void append(JSONArray target, JSONArray source) {
        for (int index = 0; index < source.length(); index++) target.put(source.opt(index));
    }

    static final class Prepared {
        final JSONArray messages;
        final JSONArray recent;
        final String summary;

        final boolean compacted;

        Prepared(JSONArray messages, JSONArray recent, String summary, boolean compacted) {
            this.compacted = compacted;
            this.messages = messages;
            this.recent = recent;
            this.summary = summary;
        }
    }
}
