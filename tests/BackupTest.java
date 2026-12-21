package au.org.openchat.voice;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class BackupTest {
    static void run() throws Exception {
        JSONObject settings = new JSONObject()
                .put("chatModel", "fixture/chat").put("chatRoute", "").put("systemPrompt", "private prompt")
                .put("temperatureTenths", 0).put("sttModel", "fixture/stt").put("language", "en")
                .put("ttsModel", "fixture/tts").put("ttsRoute", "auto").put("voice", "Kore")
                .put("instructions", "Softly").put("audioFormat", "pcm").put("pcmRate", 24000)
                .put("speakReplies", true).put("autoSummarize", true).put("summaryPrompt", "Brief")
                .put("summaryThreshold", 20).put("keepRecent", 3).put("pauseMs", 3000)
                .put("limitSeconds", 180).put("idleSeconds", 22).put("sensitivity", 37).put("textPercent", 90);
        SettingsPreset[] slots = new SettingsPreset[10];
        for (int i = 0; i < slots.length; i++) {
            if (i != 4) slots[i] = new SettingsPreset("My slot " + (i + 1), settings);
        }
        slots[0].settings.remove("temperatureTenths");
        JSONArray transcript = new JSONArray().put(Conversation.message("user", "Private text").put("capsule", "Summary α"))
                .put(Conversation.message("assistant", "Saved reply"));
        Conversation chat = Conversation.parse(new JSONObject().put("transcript", transcript)
                .put("context", new JSONArray().put(Conversation.message("assistant", "Saved reply")))
                .put("summary", "Summary α").toString());
        Backup source = new Backup(settings, "example-private-api-key", slots, chat, "Draft 🐑");
        char[] password = "  Long password 🔑 café  ".toCharArray();
        byte[] file = BackupFile.seal(source, password);
        check(!Arrays.equals(file, BackupFile.seal(source, password)), "Fresh salt and nonce");
        String bytes = new String(file, StandardCharsets.ISO_8859_1);
        for (String privateText : new String[]{"private prompt", "Private text", source.apiKey, "Saved reply", "My slot"}) {
            check(!bytes.contains(privateText), "Plaintext in encrypted backup");
        }
        Backup restored = BackupFile.open(BackupFile.read(new ByteArrayInputStream(file)), password);
        check(new JSONObject(source.encode()).similar(new JSONObject(restored.encode())), "Complete backup round trip");
        check(restored.slotCount() == 9 && restored.slots[4] == null && restored.slots[9].name.equals("My slot 10"),
                "Sparse slot positions and labels");
        reject(file, "wrong password".toCharArray());
        reject(Arrays.copyOf(file, file.length - 4), password);
        reject(new byte[12], password);
        for (int i : new int[]{0, 5, 10, 25, 40, file.length - 1}) {
            byte[] changed = file.clone();
            changed[i] ^= 1;
            reject(changed, password);
        }
        try {
            BackupFile.read(new ByteArrayInputStream(new byte[8 * 1024 * 1024 + 100]));
            throw new AssertionError("Oversize file accepted");
        } catch (BackupFile.TooLarge expected) {}
        JSONObject malformed = new JSONObject(source.encode());
        malformed.getJSONArray("slots").put(1, "invalid");
        rejectState(malformed);
        malformed = new JSONObject(source.encode());
        malformed.getJSONObject("settings").put("limitSeconds", 0);
        rejectState(malformed);
        malformed = new JSONObject(source.encode());
        malformed.getJSONObject("conversation").remove("context");
        rejectState(malformed);
        System.out.println("Encrypted backup, Unicode, sparse slots, tampering, limits and invalid state passed.");
    }

    private static void reject(byte[] bytes, char[] password) throws Exception {
        try {
            BackupFile.open(bytes, password);
            throw new AssertionError("Invalid or unauthenticated backup accepted");
        } catch (GeneralSecurityException | IOException expected) {}
    }

    private static void rejectState(JSONObject state) throws Exception {
        try {
            Backup.decode(state.toString());
            throw new AssertionError("Malformed backup accepted");
        } catch (JSONException expected) {}
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
