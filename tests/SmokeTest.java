package au.org.openchat.voice;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

public final class SmokeTest {
    private static final byte[] PCM = {0, 0, 32, -32, -16, 12};
    private static final String KEY = "fixture-key";
    private static final String MODEL = "fixture/model";

    public static void main(String[] args) throws Exception {
        byte[] wav = Wav.mono16(16000, PCM);
        ByteBuffer header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        check("RIFF".equals(new String(wav, 0, 4, StandardCharsets.US_ASCII)), "RIFF header");
        check(header.getInt(4) == 36 + PCM.length && header.getInt(24) == 16000
                && header.getInt(40) == PCM.length, "WAV rate and sizes");
        check(Arrays.equals(Arrays.copyOfRange(wav, 44, wav.length), PCM), "WAV samples");

        List<String> spoken = new ArrayList<>();
        SpeechChunks chunks = new SpeechChunks(spoken::add);
        chunks.append("This opening sentence is sufficiently long for streaming audio. ");
        check(spoken.size() == 1, "A complete first sentence reaches TTS before the reply ends");
        chunks.append("Try the **voice** picker. See [model info](https://example.com).");
        chunks.finish();
        check(spoken.get(1).equals("Try the voice picker. See model info."), "Speech cleanup");
        checkEllipses();
        checkSpeechQueue();
        checkPreset();

        AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
        AtomicReference<JSONArray> compaction = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/api/v1", exchange -> {
            try {
                fixture(exchange, wav, compaction);
            } catch (Throwable failure) {
                handlerFailure.set(failure);
                respond(exchange, 500, "application/json", bytes("{\"error\":{\"message\":\"Fixture error\"}}"));
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            Router router = new Router("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
            Router.RequestScope scope = new Router.RequestScope();
            String transcript = router.transcribe(scope, KEY, MODEL, "en", Base64.getEncoder().encodeToString(wav));
            check(transcript.equals("Android microphone test"), "Returns the transcript");
            Config config = new Config(new JSONObject().put("chatModel", MODEL).put("chatRoute", "fixture-host"));
            Conversation conversation = Conversation.empty();
            List<String> received = new ArrayList<>();
            Conversation.Prepared prepared = conversation.prepare(router, scope, config, KEY, transcript, true);
            String reply = router.chat(scope, KEY, MODEL, "fixture-host", prepared.messages, true, received::add);
            check(received.equals(Arrays.asList("Hello", " from OpenChat.")), "SSE deltas");
            check(reply.equals("Hello from OpenChat."), "Full streamed reply");
            conversation.saveTurn(prepared, transcript, reply);
            check(Conversation.parse(conversation.encode()).latestReply().equals(reply), "History round trip");
            router.speech(scope, KEY, MODEL, "fixture-host", "Kore", "Speak softly.", reply, "pcm",
                    (input, type) -> {
                        check(type.equals("audio/pcm"), "Binary content type");
                        check(Arrays.equals(read(input), PCM), "Binary response bytes");
                    });

            for (int i = 0; i < 13; i++) {
                prepared = conversation.prepare(router, scope, config, KEY, "V3", false);
                conversation.saveTurn(prepared, "V3", reply);
            }
            prepared = conversation.prepare(router, scope, config, KEY, "V4", false);
            check(prepared.messages.getJSONObject(1).getString("content").contains("Summary of older turns"),
                    "Automatic history compaction");
            check(compaction.get().getJSONObject(0).getString("content").equals(Config.DEFAULT_SUMMARY_PROMPT),
                    "Existing settings use the built-in compaction prompt");
            check(conversation.transcript().length() == 28, "Compaction preserves visible messages");
            checkConfigurableCompaction(router, scope, compaction);
            check(router.models(scope, "", Router.Catalog.CHAT).getJSONObject(0).getString("id").equals(MODEL),
                    "Catalog contract");
            check(router.speechModel(scope, "", MODEL).getString("id").equals(MODEL), "Speech options contract");

            try {
                router.transcribe(scope, KEY, "fixture/unauthorized", "", Base64.getEncoder().encodeToString(wav));
                throw new AssertionError("Expected HTTP error");
            } catch (IOException expected) {
                check(expected.getMessage().contains("401") && !expected.getMessage().contains(KEY),
                        "HTTP error and key redaction");
            }
            try {
                router.chat(scope, KEY, "fixture/interrupted", "", new JSONArray(), true, null);
                throw new AssertionError("Expected interrupted stream");
            } catch (IOException expected) {
                check(expected.getMessage().contains("interrupted"), "Incomplete chat stream is rejected");
            }
            scope.cancel();
            try {
                router.models(scope, KEY, Router.Catalog.CHAT);
                throw new AssertionError("Expected cancellation");
            } catch (java.io.InterruptedIOException expected) {
                check(scope.cancelled(), "Cancellation");
            }
            if (handlerFailure.get() != null) throw new AssertionError(handlerFailure.get());
        } finally {
            server.stop(0);
        }
        System.out.println("OpenChat WAV, speech chunking and prefetch, catalogs, STT, chat, TTS, compaction and presets passed.");
    }

    private static void checkEllipses() {
        List<String> spoken = new ArrayList<>();
        SpeechChunks chunks = new SpeechChunks(spoken::add);
        String opening = "This part is long enough to trigger the first possible boundary";
        chunks.append(opening + "..");
        chunks.append(". ");
        check(spoken.isEmpty(), "A streamed ASCII ellipsis does not end a chunk");
        chunks.append("but then… ");
        check(spoken.isEmpty(), "A Unicode ellipsis does not end a chunk");
        chunks.append("we continue. ");
        check(spoken.equals(Arrays.asList(opening + ", but then, we continue.")), "Ellipses become short speech pauses");
        chunks.append("Trailing…");
        chunks.finish();
        check("Trailing.".equals(spoken.get(1)), "Trailing ellipsis ends the spoken sentence");

        spoken.clear();
        chunks = new SpeechChunks(spoken::add);
        chunks.append(opening + "...\n\n");
        check(spoken.equals(Arrays.asList(opening + ".")), "Paragraph breaks still end chunks after ellipses");
    }

    private static void checkSpeechQueue() throws Exception {
        ExecutorService workers = Executors.newCachedThreadPool();
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch firstPlaying = new CountDownLatch(1);
        CountDownLatch secondFetched = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        SpeechQueue speech = new SpeechQueue(work -> {
            requests.incrementAndGet();
            workers.execute(work);
        }, (scope, text, body) -> {
            try (InputStream slowEnd = new InputStream() {
                @Override public int read() throws IOException {
                    await(finishFirst);
                    return -1;
                }
            }; InputStream input = text.equals("one")
                    ? new SequenceInputStream(new ByteArrayInputStream(bytes(text)), slowEnd)
                    : new ByteArrayInputStream(bytes(text))) {
                body.accept(input, "audio/pcm");
            }
            if (text.equals("two")) secondFetched.countDown();
        });
        try {
            speech.add("one");
            Future<List<String>> playback = workers.submit(() -> {
                List<String> played = new ArrayList<>();
                speech.play((scope, audio) -> {
                    int firstByte = audio.read();
                    check(firstByte != -1, "Each segment contains audio");
                    if (played.isEmpty()) firstPlaying.countDown();
                    played.add((char) firstByte + new String(read(audio), StandardCharsets.UTF_8));
                });
                return played;
            });
            await(firstPlaying);
            speech.add("two");
            speech.add("three");
            speech.finish();
            await(secondFetched);
            check(requests.get() == 2, "Only one segment ahead is fetched while playback is busy");
            finishFirst.countDown();
            check(playback.get(5, TimeUnit.SECONDS).equals(Arrays.asList("one", "two", "three")),
                    "Audio plays in text order");

            SpeechQueue failed = new SpeechQueue(workers, (scope, text, body) -> {
                throw new IOException("Fixture speech error");
            });
            failed.add("one");
            failed.finish();
            try {
                failed.play((scope, audio) -> read(audio));
                throw new AssertionError("Expected a speech fetch error");
            } catch (IOException expected) {
                check("Fixture speech error".equals(expected.getMessage()), "Speech fetch errors reach playback");
            }

            CountDownLatch buffering = new CountDownLatch(1);
            CountDownLatch stopped = new CountDownLatch(1);
            SpeechQueue cancelled = new SpeechQueue(workers, (scope, text, body) -> {
                buffering.countDown();
                try {
                    body.accept(new ByteArrayInputStream(new byte[512 * 1024]), "audio/pcm");
                } finally {
                    stopped.countDown();
                }
            });
            cancelled.add("buffered audio");
            await(buffering);
            cancelled.cancel();
            await(stopped);
        } finally {
            speech.cancel();
            finishFirst.countDown();
            workers.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            check(latch.await(5, TimeUnit.SECONDS), "Speech fixture timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private static void checkPreset() {
        JSONObject settings = new JSONObject()
                .put("chatModel", MODEL).put("chatRoute", "fixture-host").put("systemPrompt", "Act as Cam's coach.")
                .put("sttModel", "fixture/stt").put("language", "en").put("ttsModel", "fixture/tts")
                .put("ttsRoute", "voice-provider").put("voice", "Kore").put("instructions", "Speak softly.")
                .put("audioFormat", "wav").put("pcmRate", 48000).put("pauseMs", 2000).put("speakReplies", false)
                .put("autoSummarize", false).put("summaryPrompt", "Retain decisions.").put("summaryThreshold", 31)
                .put("keepRecent", 5);
        SettingsPreset restored = SettingsPreset.decode(new SettingsPreset("Coach", settings).encode());
        check("Coach".equals(restored.name), "Preset keeps its name");
        check(restored.settings.similar(settings), "Preset round-trips all settings");
        String older = new JSONObject(restored.encode()).put("encryptedKey", "unused-legacy-key").toString();
        check(!new JSONObject(SettingsPreset.decode(older).encode()).has("encryptedKey"),
                "Presets use the app-wide key and ignore older per-preset keys");
        Config config = new Config(restored.settings);
        check(!config.autoSummarize && config.summaryThreshold == 31 && config.keepRecent == 5
                && config.summaryInstruction().equals("Retain decisions."), "Preset restores compaction options");
        check(!SettingsPreset.preferenceKey(1).equals(SettingsPreset.preferenceKey(10)), "Distinct first and last slots");
        try {
            SettingsPreset.preferenceKey(11);
            throw new AssertionError("Expected invalid slot rejection");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("slot"), "Slot limit");
        }
    }

    private static void checkConfigurableCompaction(Router router, Router.RequestScope scope,
            AtomicReference<JSONArray> compaction) throws Exception {
        JSONArray history = new JSONArray().put(Conversation.message("user", "First question"))
                .put(Conversation.message("assistant", "First answer"))
                .put(Conversation.message("user", "Second question"))
                .put(Conversation.message("assistant", "Second answer"));
        Conversation current = Conversation.parse(new JSONObject().put("context", history)
                .put("transcript", history).put("summary", "Earlier context").toString());
        JSONObject settings = new JSONObject().put("chatModel", MODEL).put("chatRoute", "fixture-host")
                .put("summaryThreshold", 4).put("keepRecent", 1).put("summaryPrompt", "Keep dates and decisions.");

        compaction.set(null);
        Conversation.Prepared atLimit = current.prepare(router, scope, new Config(settings), KEY, "Next", false);
        check(compaction.get() == null && atLimit.recent.length() == 4, "Compaction waits until the threshold is exceeded");
        settings.put("summaryThreshold", 3);
        Conversation.Prepared compacted = current.prepare(router, scope, new Config(settings), KEY, "Next", false);
        JSONArray summarizerMessages = compaction.get();
        check("Keep dates and decisions.".equals(summarizerMessages.getJSONObject(0).getString("content")),
                "Custom system prompt reaches the summariser");
        String input = summarizerMessages.getJSONObject(1).getString("content");
        JSONObject data = new JSONObject(input.substring(input.indexOf('\n') + 1));
        check(data.getJSONArray("messages").length() == 3 && "Earlier context".equals(data.getString("previous_summary")),
                "Prior summary and only older messages reach the summariser");
        check(compacted.recent.length() == 1 && "Second answer".equals(compacted.recent.getJSONObject(0).getString("content")),
                "Configured recent messages stay verbatim");
        check(compacted.messages.length() == 4
                && "assistant".equals(compacted.messages.getJSONObject(2).getString("role")),
                "Odd retention keeps alternating chat roles");

        settings.put("keepRecent", 0).put("summaryPrompt", "  ");
        Conversation.Prepared summaryOnly = current.prepare(router, scope, new Config(settings), KEY, "Next", false);
        check(summaryOnly.recent.length() == 0 && summaryOnly.summary.equals("Summary of older turns"),
                "Zero retention uses the summary without prior messages");
        check(compaction.get().getJSONObject(0).getString("content").equals(Config.DEFAULT_SUMMARY_PROMPT),
                "Blank compaction prompt uses the default");

        compaction.set(null);
        settings.put("autoSummarize", false);
        Conversation.Prepared disabled = current.prepare(router, scope, new Config(settings), KEY, "Next", false);
        check(compaction.get() == null && disabled.recent.length() == 4, "Disabled compaction preserves full context");
        settings.put("autoSummarize", true).put("summaryPrompt", "Simulate failed summary");
        Conversation.Prepared failed = current.prepare(router, scope, new Config(settings), KEY, "Next", false);
        check(failed.recent.length() == 4 && "Earlier context".equals(failed.summary),
                "Failed compaction preserves older context");
    }

    private static void fixture(HttpExchange exchange, byte[] wav,
            AtomicReference<JSONArray> compaction) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("GET")) {
            check(exchange.getRequestHeaders().getFirst("Authorization") == null, "Catalog requests have no key");
            String response = path.endsWith(MODEL) ? "{\"id\":\"fixture/model\"}"
                    : "{\"data\":[{\"id\":\"fixture/model\"}]}";
            respond(exchange, 200, "application/json", bytes(response));
            return;
        }
        check(("Bearer " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization")), "Authorization");
        JSONObject body = new JSONObject(new String(read(exchange.getRequestBody()), StandardCharsets.UTF_8));
        String model = body.getString("model");
        if (path.endsWith("/audio/transcriptions")) {
            JSONObject audio = body.getJSONObject("input_audio");
            check("wav".equals(audio.getString("format")), "STT format");
            check(Arrays.equals(Base64.getDecoder().decode(audio.getString("data")), wav), "STT audio");
            check(!body.has("provider"), "STT request does not pin a route");
            if (model.equals("fixture/unauthorized")) {
                respond(exchange, 401, "application/json", bytes("{\"error\":{\"message\":\"Invalid " + KEY + "\"}}"));
                return;
            }
            check(model.equals(MODEL) && "en".equals(body.getString("language")), "STT model and language");
            respond(exchange, 200, "application/json", bytes("{\"text\":\" Android microphone test \"}"));
        } else if (path.endsWith("/chat/completions")) {
            if (model.equals("fixture/interrupted")) {
                respond(exchange, 200, "text/event-stream", bytes("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"},\"finish_reason\":null}]}\n\n"));
                return;
            }
            check(body.getJSONArray("messages").length() >= 2, "Chat messages");
            check("fixture-host".equals(body.getJSONObject("provider").getJSONArray("only").getString(0)),
                    "Chat route");
            if (body.getBoolean("stream")) {
                respond(exchange, 200, "text/event-stream", bytes(": keep-alive\r\n\r\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\" from OpenChat.\"},\"finish_reason\":\"stop\"}]}\n\n"
                        + "data: [DONE]\n\n"));
            } else {
                JSONArray messages = body.getJSONArray("messages");
                compaction.set(messages);
                if ("Simulate failed summary".equals(messages.getJSONObject(0).getString("content"))) {
                    respond(exchange, 500, "application/json", bytes("{\"error\":{\"message\":\"Summary failed\"}}"));
                    return;
                }
                respond(exchange, 200, "application/json",
                        bytes("{\"choices\":[{\"message\":{\"content\":\"Summary of older turns\"}}]}"));
            }
        } else {
            check(path.endsWith("/audio/speech"), "Dedicated speech endpoint");
            check(model.equals(MODEL) && "pcm".equals(body.getString("response_format")), "TTS settings");
            check("Kore".equals(body.getString("voice")) && "Speak softly.".equals(body.getString("instructions")),
                    "TTS voice and delivery");
            check("Hello from OpenChat.".equals(body.getString("input")), "TTS receives chat text");
            check("fixture-host".equals(body.getJSONObject("provider").getJSONArray("only").getString(0)),
                    "TTS route");
            respond(exchange, 200, "audio/pcm", PCM);
        }
    }

    private static void respond(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static byte[] read(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
        return output.toByteArray();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
