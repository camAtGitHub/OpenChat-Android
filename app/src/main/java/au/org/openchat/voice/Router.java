package au.org.openchat.voice;

import java.io.BufferedReader;
import java.io.FilterOutputStream;
import java.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Router {
    interface TextDelta { void accept(String text); }
    interface AudioBody { void accept(InputStream input, String mediaType) throws IOException; }

    enum Catalog {
        CHAT("/models?input_modalities=text&output_modalities=text"),
        TRANSCRIPTION("/audio/transcriptions/models"),
        SPEECH("/audio/speech/models");

        final String path;
        Catalog(String path) { this.path = path; }
    }

    static final class RequestScope {
        private final Set<HttpURLConnection> connections = new HashSet<>();
        private volatile boolean cancelled;

        boolean cancelled() { return cancelled; }

        void check() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Cancelled");
            }
        }

        synchronized void add(HttpURLConnection connection) throws IOException {
            check();
            connections.add(connection);
        }

        synchronized void remove(HttpURLConnection connection) {
            connections.remove(connection);
        }

        void cancel() {
            List<HttpURLConnection> active;
            synchronized (this) {
                cancelled = true;
                active = new ArrayList<>(connections);
            }
            if (!active.isEmpty()) {
                new Thread(() -> active.forEach(HttpURLConnection::disconnect), "openrouter-cancel").start();
            }
        }
    }

    private interface Body<T> {
        T read(InputStream input, String mediaType) throws IOException, JSONException;
    }

    private final String base;

    Router() { this("https://openrouter.ai/api/v1"); }
    Router(String base) { this.base = base; }

    String transcribe(RequestScope scope, String key, String model, String language,
            Wav wave) throws IOException, JSONException {
        JSONObject metadata = new JSONObject().put("model", model);
        if (!language.isEmpty()) metadata.put("language", language);
        // Stream Base64 directly into the JSON string instead of making several full-size copies.
        String fields = metadata.toString();
        byte[] prefix = (fields.substring(0, fields.length() - 1)
                + ",\"input_audio\":{\"format\":\"wav\",\"data\":\"").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = "\"}}".getBytes(StandardCharsets.UTF_8);
        int length = prefix.length + 4 * ((wave.byteLength() + 2) / 3) + suffix.length;
        JSONObject result = send(scope, key, "/audio/transcriptions", length, output -> {
            output.write(prefix);
            // Closing the encoder flushes its padding. Keep the connection open for the suffix.
            try (OutputStream encoded = Base64.getEncoder().wrap(new FilterOutputStream(output) {
                @Override public void write(byte[] bytes, int start, int count) throws IOException {
                    scope.check();
                    out.write(bytes, start, count);
                }
                @Override public void close() {}
            })) {
                wave.writeTo(encoded);
            }
            output.write(suffix);
        }, "application/json", Router::readJson);
        if (!(result.opt("text") instanceof String)) {
            throw new IOException("OpenRouter returned no transcript.");
        }
        return result.getString("text").trim();
    }

    String chat(RequestScope scope, String key, String model, String provider, JSONArray messages,
            boolean stream, int temperatureTenths, TextDelta delta) throws IOException, JSONException {
        JSONObject payload = new JSONObject().put("model", model)
                .put("messages", messages).put("stream", stream);
        if (temperatureTenths != Config.MODEL_DEFAULT) payload.put("temperature", temperatureTenths / 10.0);
        route(payload, provider);
        return request(scope, key, "/chat/completions", payload,
                stream ? "text/event-stream" : "application/json", (input, type) -> {
                    if (stream && type.startsWith("text/event-stream")) {
                        return readCompletion(scope, input, delta);
                    }
                    JSONObject response = new JSONObject(readText(input, 4_000_000));
                    checkError(response);
                    JSONObject message = response.getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message");
                    String text = contentText(message);
                    if (delta != null && !text.isEmpty()) delta.accept(text);
                    if (text.trim().isEmpty()) throw new IOException("The chat model returned no text.");
                    return text;
                });
    }

    void speech(RequestScope scope, String key, String model, String provider, String voice,
            String instructions, String text, String format, AudioBody body)
            throws IOException, JSONException {
        JSONObject payload = new JSONObject().put("model", model)
                .put("input", text).put("response_format", format);
        if (!voice.isEmpty()) payload.put("voice", voice);
        if (!instructions.isEmpty()) payload.put("instructions", instructions);
        route(payload, provider);
        request(scope, key, "/audio/speech", payload, "*/*", (input, type) -> {
            if (!type.isEmpty() && !type.startsWith("audio/") && !type.startsWith("application/octet-stream")) {
                if (type.startsWith("application/json")) {
                    checkError(new JSONObject(readText(input, 8192)));
                }
                throw new IOException("OpenRouter returned " + type + " for a speech request.");
            }
            body.accept(input, type);
            return null;
        });
    }

    JSONArray models(RequestScope scope, String key, Catalog catalog) throws IOException, JSONException {
        return json(scope, key, catalog.path, null).getJSONArray("data");
    }

    JSONObject speechModel(RequestScope scope, String key, String model) throws IOException, JSONException {
        if (!model.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._:-]+")) {
            throw new IOException("Enter an OpenRouter speech model ID first.");
        }
        return json(scope, key, "/audio/speech/models/" + model, null);
    }

    private static String readCompletion(RequestScope scope, InputStream input, TextDelta delta)
            throws IOException, JSONException {
        StringBuilder reply = new StringBuilder();
        StringBuilder event = new StringBuilder();
        String finish = "";
        boolean done = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                scope.check();
                if (line.startsWith("data:")) {
                    if (event.length() > 0) event.append('\n');
                    event.append(line.substring(5).trim());
                } else if (line.isEmpty() && event.length() > 0) {
                    if ("[DONE]".contentEquals(event)) {
                        done = true;
                        break;
                    }
                    JSONObject response = new JSONObject(event.toString());
                    event.setLength(0);
                    checkError(response);
                    JSONArray choices = response.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) continue;
                    JSONObject choice = choices.getJSONObject(0);
                    Object finishReason = choice.opt("finish_reason");
                    String reason = finishReason instanceof String ? (String) finishReason : "";
                    if (!reason.isEmpty()) finish = reason;
                    if ("error".equals(reason)) throw new IOException("OpenRouter stopped the chat stream with an error.");
                    JSONObject message = choice.optJSONObject("delta");
                    if (message == null) message = choice.optJSONObject("message");
                    String piece = contentText(message);
                    if (piece.isEmpty()) continue;
                    reply.append(piece);
                    if (delta != null) delta.accept(piece);
                }
            }
        }
        scope.check();
        if (!done && finish.isEmpty()) throw new IOException("The chat response was interrupted.");
        if (reply.toString().trim().isEmpty()) throw new IOException("The chat model returned no text.");
        return reply.toString();
    }

    private static String contentText(JSONObject message) {
        if (message == null) return "";
        Object content = message.opt("content");
        if (content instanceof String) return (String) content;
        StringBuilder result = new StringBuilder();
        if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) result.append(part.optString("text", ""));
            }
        }
        return result.toString();
    }

    private JSONObject json(RequestScope scope, String key, String path, JSONObject payload)
            throws IOException, JSONException {
        return request(scope, key, path, payload, "application/json", Router::readJson);
    }

    private static JSONObject readJson(InputStream input, String type) throws IOException, JSONException {
        JSONObject response = new JSONObject(readText(input, 12_000_000));
        checkError(response);
        return response;
    }

    private interface Upload { void write(OutputStream output) throws IOException; }

    private <T> T request(RequestScope scope, String key, String path, JSONObject payload,
            String accept, Body<T> body) throws IOException, JSONException {
        if (payload == null) return send(scope, key, path, 0, null, accept, body);
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        return send(scope, key, path, bytes.length, output -> output.write(bytes), accept, body);
    }

    private <T> T send(RequestScope scope, String key, String path, int length, Upload upload,
            String accept, Body<T> body) throws IOException, JSONException {
        scope.check();
        HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            scope.add(connection);
            // Keep the bearer token on the configured API origin even if the server redirects.
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(60_000);
            connection.setRequestProperty("Accept", accept);
            if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
            if (upload != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(length);
                try (OutputStream output = connection.getOutputStream()) {
                    upload.write(output);
                }
            }
            int status = connection.getResponseCode();
            scope.check();
            if (status < 200 || status >= 300) {
                String detail = "";
                try (InputStream error = connection.getErrorStream()) {
                    if (error != null) {
                        String raw = readText(error, 16_384);
                        try {
                            JSONObject decoded = new JSONObject(raw).optJSONObject("error");
                            if (decoded != null) detail = decoded.optString("message", "");
                        } catch (JSONException ignored) {
                            // Use the HTTP status when the server returns a non-JSON error.
                        }
                    }
                } catch (IOException ignored) {
                    // The HTTP status is still available.
                }
                throw new IOException("OpenRouter HTTP " + status
                        + (detail.isEmpty() ? "" : " · " + (key.isEmpty() ? detail : detail.replace(key, "[redacted]"))));
            }
            try (InputStream input = connection.getInputStream()) {
                String type = connection.getContentType();
                return body.read(input, type == null ? "" : type.toLowerCase(java.util.Locale.ROOT));
            }
        } finally {
            scope.remove(connection);
            connection.disconnect();
        }
    }

    private static String readText(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (output.size() + count > limit) throw new IOException("OpenRouter response exceeded the size limit.");
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void checkError(JSONObject response) throws IOException {
        Object error = response.opt("error");
        if (error instanceof JSONObject) {
            throw new IOException(((JSONObject) error).optString("message", "OpenRouter request failed."));
        }
        if (error instanceof String && !((String) error).isEmpty()) throw new IOException((String) error);
    }

    private static void route(JSONObject payload, String provider) throws JSONException {
        if (!provider.isEmpty()) {
            payload.put("provider", new JSONObject().put("only", new JSONArray().put(provider)));
        }
    }
}
