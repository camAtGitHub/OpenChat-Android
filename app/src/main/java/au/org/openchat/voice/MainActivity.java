package au.org.openchat.voice;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int MIC_PERMISSION = 17;

    private final ExecutorService workers = Executors.newCachedThreadPool();
    // Serialize AudioRecord owners so a closing meter never races the next recording.
    private final ExecutorService microphone = Executors.newSingleThreadExecutor();
    private final Router router = new Router();

    private AppStore store;
    private SpeechOutput output;
    private Config config;
    private Conversation conversation;
    private String apiKey = "";
    private String draft = "";
    private String status = "";
    private boolean errorStatus, foreground, handsFree, pendingHandsFree, permissionPending;
    private MicCapture capture;
    private Turn active;

    private Ui ui;
    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout messages;
    private TextView statusView, placeholder;
    private RecordingRing ring;
    private EditText composer;
    private Button recordButton, sendButton, handsButton, stopButton, replayButton, settingsButton, clearButton;
    private SettingsScreen settings;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new Ui(this);
        store = new AppStore(this);
        output = new SpeechOutput(this);
        config = store.config();
        conversation = store.conversation();
        try {
            apiKey = store.apiKey();
        } catch (Exception failure) {
            status = "Open Settings and re-enter your OpenRouter key.";
            errorStatus = true;
        }
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BACKGROUND);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(root);
        showChat();
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        if (settings != null) settings.setForeground(true);
    }

    @Override protected void onStop() {
        foreground = false;
        if (settings != null) settings.setForeground(false);
        cancelWork(false);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (settings != null) settings.close();
        microphone.shutdownNow();
        workers.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (settings != null) {
            if (!settings.saving()) showChat();
        }
        else if (active != null || capture != null || handsFree) cancelWork(true);
        else super.onBackPressed();
    }

    private void showChat() {
        if (settings != null) settings.close();
        settings = null;
        ui.textPercent = config.textPercent;
        root.removeAllViews();
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(10));
        page.setFocusableInTouchMode(true);
        root.addView(page, new FrameLayout.LayoutParams(MATCH, MATCH));

        LinearLayout header = ui.row();
        TextView title = ui.title("OpenChat Voice", 24, Ui.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        settingsButton = ui.button("Settings", false, this::showSettings);
        header.addView(settingsButton, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(header, new LinearLayout.LayoutParams(MATCH, WRAP));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, ui.dp(8), 0, ui.dp(10));
        messages = ui.column();
        scroll.addView(messages, new ScrollView.LayoutParams(MATCH, WRAP));
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));

        statusView = ui.text("", 14, Ui.MUTED);
        statusView.setMinHeight(ui.dp(30));
        statusView.setGravity(Gravity.CENTER_VERTICAL);
        statusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusView.setTextIsSelectable(true);
        LinearLayout statusRow = ui.row();
        ring = new RecordingRing(this);
        statusRow.addView(ring, ui.spaced(ui.dp(28), ui.dp(28), 0, 0, 8, 0));
        statusRow.addView(statusView, new LinearLayout.LayoutParams(0, WRAP, 1));
        page.addView(statusRow, ui.spaced(MATCH, WRAP, 0, 3, 0, 5));

        LinearLayout inputRow = ui.row();
        inputRow.setGravity(Gravity.BOTTOM);
        composer = ui.input("Message", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, draft);
        composer.setMaxLines(4);
        composer.setContentDescription("Message");
        inputRow.addView(composer, new LinearLayout.LayoutParams(0, WRAP, 1));
        sendButton = ui.button("Send", true, this::sendTyped);
        inputRow.addView(sendButton, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(inputRow, new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout voiceRow = ui.row();
        recordButton = ui.button("Record", false, () -> {
            if (capture != null) {
                capture.send();
                recordButton.setEnabled(false);
                setStatus("Finishing recording…", false);
            } else {
                requestMic(false);
            }
        });
        voiceRow.addView(recordButton, new LinearLayout.LayoutParams(0, WRAP, 1));
        handsButton = ui.button("Hands-free", false, () -> {
            if (handsFree) cancelWork(true);
            else requestMic(true);
        });
        LinearLayout.LayoutParams handsLayout = new LinearLayout.LayoutParams(0, WRAP, 1);
        handsLayout.leftMargin = ui.dp(8);
        voiceRow.addView(handsButton, handsLayout);
        stopButton = ui.button("Cancel", false, () -> cancelWork(true));
        voiceRow.addView(stopButton, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(voiceRow, ui.spaced(MATCH, WRAP, 0, 8, 0, 0));

        LinearLayout actions = ui.row();
        replayButton = ui.button("Replay reply", false, () -> speak(conversation.latestReply()));
        clearButton = ui.button("New chat", false, this::confirmClear);
        actions.addView(replayButton, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams clearLayout = new LinearLayout.LayoutParams(0, WRAP, 1);
        clearLayout.leftMargin = ui.dp(8);
        actions.addView(clearButton, clearLayout);
        page.addView(actions, ui.spaced(MATCH, WRAP, 0, 8, 0, 0));

        composer.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                draft = s.toString();
                refreshControls();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        page.requestFocus();
        renderHistory();
        refreshControls();
    }

    private void showSettings() {
        hideKeyboard();
        settings = new SettingsScreen(this, ui, router, workers, microphone, store, config, apiKey,
                (next, key) -> {
                    config = next;
                    apiKey = key;
                    setStatus("", false);
                    showChat();
                }, this::showChat, this::speak, draft, backup -> {
                    config = new Config(backup.config);
                    apiKey = backup.apiKey;
                    conversation = backup.conversation;
                    draft = backup.draft;
                    setStatus("Backup restored.", false);
                    showChat();
                });
        root.removeAllViews();
        root.addView(settings.view(), new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (settings != null) settings.documentResult(requestCode, resultCode, data);
        else if (BackupControls.handles(requestCode)) {
            setStatus("Backup interrupted. Please try again in Settings.", true);
        }
    }

    private void renderHistory() {
        messages.removeAllViews();
        JSONArray transcript = conversation.transcript();
        placeholder = null;
        if (transcript.length() == 0) {
            placeholder = ui.text(apiKey.isEmpty()
                    ? "Add your OpenRouter API key in Settings to start."
                    : "Type a message, tap Record, or start a hands-free conversation.", 16, Ui.MUTED);
            placeholder.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(10));
            messages.addView(placeholder);
        }
        for (int i = 0; i < transcript.length(); i++) {
            JSONObject item = transcript.optJSONObject(i);
            if (item != null && item.has("capsule")) addCapsule(item.optString("capsule"), -1);
            if (item != null) addMessage("user".equals(item.optString("role")), item.optString("content"));
        }
        scrollDown();
    }

    private void addCapsule(String capsule, int index) {
        LinearLayout section = ui.column();
        LinearLayout toggle = ui.row();
        toggle.setMinimumHeight(ui.dp(48));
        toggle.setFocusable(true);
        TextView label = ui.text("Summary  ›", 13, Ui.MUTED);
        TextView detail = ui.text(capsule, 14, Ui.TEXT);
        detail.setTextIsSelectable(true);
        detail.setBackground(ui.rounded(Ui.PANEL, 12));
        detail.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        detail.setVisibility(View.GONE);
        for (int i = 0; i < 2; i++) {
            View line = new View(this);
            line.setBackgroundColor(Ui.USER);
            toggle.addView(line, new LinearLayout.LayoutParams(0, ui.dp(1), 1));
            if (i == 0) toggle.addView(label, ui.spaced(WRAP, WRAP, 12, 0, 12, 0));
        }
        toggle.setContentDescription("Show conversation summary");
        toggle.setOnClickListener(v -> {
            boolean show = detail.getVisibility() == View.GONE;
            detail.setVisibility(show ? View.VISIBLE : View.GONE);
            label.setText(show ? "Summary  ⌄" : "Summary  ›");
            v.setContentDescription(show ? "Hide conversation summary" : "Show conversation summary");
        });
        section.addView(toggle, new LinearLayout.LayoutParams(MATCH, WRAP));
        section.addView(detail, ui.spaced(MATCH, WRAP, 0, 0, 0, 10));
        messages.addView(section, index, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private TextView addMessage(boolean user, String text) {
        if (placeholder != null) {
            messages.removeView(placeholder);
            placeholder = null;
        }
        LinearLayout bubble = ui.column();
        bubble.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
        bubble.setBackground(ui.rounded(user ? Ui.USER : Ui.PANEL, 15));
        bubble.addView(ui.title(user ? "You" : "Assistant", 13, user ? Ui.ACCENT : Ui.MUTED));
        TextView body = ui.text(text, 17, Ui.TEXT);
        body.setTextIsSelectable(true);
        bubble.addView(body, ui.spaced(MATCH, WRAP, 0, 4, 0, 0));
        messages.addView(bubble, ui.spaced(MATCH, WRAP, user ? 22 : 0, 0, user ? 0 : 22, 9));
        return body;
    }

    private void scrollDown() {
        ScrollView target = scroll;
        LinearLayout content = messages;
        target.post(() -> target.scrollTo(0, content.getHeight()));
    }

    private void setStatus(String message, boolean failure) {
        status = message == null ? "" : message;
        errorStatus = failure;
        refreshControls();
    }

    private void refreshControls() {
        if (settings != null || statusView == null) return;
        if (capture == null) ring.setVisibility(View.GONE);
        boolean busy = active != null || capture != null;
        statusView.setText(status.isEmpty() ? (apiKey.isEmpty() ? "Setup required" : "Ready") : status);
        statusView.setTextColor(errorStatus ? Ui.ERROR : Ui.MUTED);
        sendButton.setEnabled(!busy && !draft.trim().isEmpty());
        recordButton.setText(capture == null ? "Record" : "Send audio");
        recordButton.setEnabled(active == null && !permissionPending && (capture == null || !capture.finishing()));
        handsButton.setText(handsFree ? "End hands-free" : "Hands-free");
        handsButton.setEnabled(handsFree || (!busy && !permissionPending));
        stopButton.setVisibility(busy && !handsFree ? View.VISIBLE : View.GONE);
        settingsButton.setEnabled(!busy && !permissionPending);
        replayButton.setEnabled(!busy && !conversation.latestReply().isEmpty());
        clearButton.setEnabled(!busy && conversation.transcript().length() > 0);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("Start a new chat?")
                .setMessage("This clears the conversation saved on this phone.")
                .setNegativeButton("Keep chat", null)
                .setPositiveButton("New chat", (dialog, which) -> {
                    conversation = Conversation.empty();
                    store.saveConversation(conversation);
                    setStatus("", false);
                    renderHistory();
                }).show();
    }

    private boolean readyToConnect() {
        if (!apiKey.isEmpty()) return true;
        setStatus("Add your OpenRouter API key to continue.", false);
        showSettings();
        return false;
    }

    private void sendTyped() {
        String question = composer.getText().toString().trim();
        if (question.isEmpty() || active != null || capture != null || !readyToConnect()) return;
        hideKeyboard();
        composer.setText("");
        Turn turn = new Turn();
        active = turn;
        ask(turn, question, config.speakReplies);
    }

    private void requestMic(boolean continuous) {
        if (!foreground || settings != null || active != null || capture != null || !readyToConnect()) return;
        hideKeyboard();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingHandsFree = continuous;
            permissionPending = true;
            refreshControls();
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
            return;
        }
        beginVoice(continuous);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == SettingsScreen.METER_PERMISSION) {
            if (settings != null) settings.meterPermissionResult();
            return;
        }
        if (code != MIC_PERMISSION) return;
        permissionPending = false;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (foreground && settings == null && capture == null && active == null) beginVoice(pendingHandsFree);
            else refreshControls();
        } else {
            setStatus("Microphone denied. Allow it in Android app permissions to record.", true);
        }
    }

    private void beginVoice(boolean continuous) {
        handsFree = continuous;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        startCapture();
    }

    private void startCapture() {
        if (!foreground || settings != null) return;
        MicCapture mic = new MicCapture();
        capture = mic;
        boolean autoStop = handsFree;
        Config selected = config;
        setStatus("Opening microphone…", false);
        microphone.execute(() -> mic.record(autoStop, selected, new MicCapture.Listener() {
            @Override public void ready() {
                runOnUiThread(() -> {
                    if (capture == mic && !mic.finishing()) setStatus(autoStop ? "Listening… Speak when ready."
                            : "Recording… Tap Send audio when you finish.", false);
                });
            }
            @Override public void progress(float remaining) {
                runOnUiThread(() -> {
                    if (capture != mic || mic.finishing()) return;
                    if (autoStop && ring.getVisibility() != View.VISIBLE) setStatus("Recording…", false);
                    ring.update(remaining);
                });
            }
            @Override public void finished(Wav wave, String message) {
                runOnUiThread(() -> {
                    if (capture != mic) return;
                    capture = null;
                    if (!handsFree) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    if (wave == null) {
                        stopHandsFree();
                        setStatus(message, message.startsWith("Microphone"));
                    } else {
                        transcribe(wave);
                    }
                });
            }
        }));
    }

    private void transcribe(Wav wave) {
        Turn turn = new Turn();
        active = turn;
        Config selected = config;
        String key = apiKey;
        setStatus("Transcribing…", false);
        workers.execute(() -> {
            try {
                String transcript = router.transcribe(turn.scope, key, selected.sttModel, selected.language, wave);
                runOnUiThread(() -> {
                    if (active != turn) return;
                    if (transcript.isEmpty()) {
                        active = null;
                        stopHandsFree();
                        setStatus("No speech was transcribed.", false);
                    } else {
                        ask(turn, transcript, selected.speakReplies || handsFree);
                    }
                });
            } catch (Exception failure) {
                fail(turn, "Transcription", failure);
            }
        });
    }

    private void ask(Turn turn, String question, boolean speakReply) {
        turn.question = question;
        addMessage(true, question);
        TextView response = addMessage(false, "");
        scrollDown();
        setStatus("Waiting for a reply…", false);
        Conversation history = conversation;
        Config selected = config;
        String key = apiKey;
        SpeechChunks chunks = speakReply ? startSpeech(turn, selected, key) : null;
        workers.execute(() -> {
            try {
                Conversation.Prepared prepared = history.prepare(router, turn.scope, selected, key, question, speakReply);
                StringBuilder partial = new StringBuilder();
                long[] lastPaint = {0};
                String reply = router.chat(turn.scope, key, selected.chatModel, selected.chatRoute,
                        prepared.messages, true, selected.temperatureTenths, delta -> {
                            partial.append(delta);
                            if (chunks != null) chunks.append(delta);
                            long now = SystemClock.uptimeMillis();
                            if (now - lastPaint[0] >= 55) {
                                lastPaint[0] = now;
                                String visible = partial.toString();
                                runOnUiThread(() -> {
                                    if (active != turn) return;
                                    response.setText(visible);
                                    scrollDown();
                                });
                            }
                        });
                if (chunks != null) {
                    chunks.finish();
                    turn.speech.finish();
                }
                runOnUiThread(() -> {
                    if (active != turn) return;
                    try {
                        history.saveTurn(prepared, question, reply);
                    } catch (Exception failure) {
                        fail(turn, "Conversation", failure);
                        return;
                    }
                    store.saveConversation(history);
                    if (prepared.compacted) addCapsule(prepared.summary, messages.getChildCount() - 2);
                    response.setText(reply);
                    scrollDown();
                    turn.chatDone = true;
                    if (!turn.speechDone && !turn.playing) setStatus("Preparing speech…", false);
                    complete(turn);
                });
            } catch (Exception failure) {
                fail(turn, "Chat", failure);
            }
        });
    }

    private SpeechChunks startSpeech(Turn turn, Config selected, String key) {
        turn.speechDone = false;
        SpeechQueue speech = new SpeechQueue(workers, (scope, text, body) ->
                router.speech(scope, key, selected.ttsModel, selected.ttsRoute, selected.voice,
                        selected.instructions, text, selected.audioFormat, (input, mediaType) -> {
                            SpeechOutput.checkFormat(selected.audioFormat, mediaType);
                            body.accept(input, mediaType);
                        }));
        turn.speech = speech;
        workers.execute(() -> {
            String failureMessage = "";
            try {
                speech.play((scope, input) -> output.play(scope, input, selected.audioFormat,
                        selected.pcmRate, () -> runOnUiThread(() -> {
                            if (active != turn) return;
                            turn.playing = true;
                            setStatus("Speaking…", false);
                        })));
            } catch (Exception failure) {
                failureMessage = message(failure, key);
            }
            String result = failureMessage;
            runOnUiThread(() -> {
                if (active != turn) return;
                turn.speechDone = true;
                turn.speechError = result;
                complete(turn);
            });
        });
        return new SpeechChunks(speech::add);
    }

    private void speak(String text) {
        if (text.isEmpty() || !foreground || active != null || capture != null || !readyToConnect()) return;
        Turn turn = new Turn();
        turn.chatDone = true;
        active = turn;
        setStatus("Preparing speech…", false);
        SpeechChunks chunks = startSpeech(turn, config, apiKey);
        chunks.append(text);
        chunks.finish();
        turn.speech.finish();
    }

    private void complete(Turn turn) {
        if (active != turn || !turn.chatDone || !turn.speechDone) return;
        active = null;
        if (!turn.speechError.isEmpty()) {
            stopHandsFree();
            setStatus("Speech · " + turn.speechError, true);
        } else if (handsFree) {
            startCapture();
        } else {
            setStatus("", false);
        }
    }

    private void fail(Turn turn, String stage, Exception failure) {
        runOnUiThread(() -> {
            if (active != turn) return;
            cancelWork(false);
            setStatus(stage + " · " + message(failure, apiKey), true);
        });
    }

    private void cancelWork(boolean showStatus) {
        boolean hadWork = capture != null || active != null || handsFree;
        stopHandsFree();
        if (capture != null) {
            capture.cancel();
            capture = null;
        }
        if (active != null) {
            Turn turn = active;
            active = null;
            turn.scope.cancel();
            if (turn.speech != null) turn.speech.cancel();
            if (!turn.chatDone && !turn.question.isEmpty() && settings == null) {
                if (draft.trim().isEmpty()) composer.setText(turn.question);
                renderHistory();
            }
        }
        if (hadWork) setStatus(showStatus ? "Stopped." : "", false);
    }

    private void stopHandsFree() {
        handsFree = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (focus != null) {
            keyboard.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            focus.clearFocus();
        }
    }

    static String message(Exception failure, String key) {
        String text = failure.getMessage();
        if (text == null || text.trim().isEmpty()) text = failure.getClass().getSimpleName();
        if (!key.isEmpty()) text = text.replace(key, "[redacted]");
        return text.length() > 350 ? text.substring(0, 350) + "…" : text;
    }

    private static final class Turn {
        final Router.RequestScope scope = new Router.RequestScope();
        SpeechQueue speech;
        boolean chatDone, playing;
        boolean speechDone = true;
        String speechError = "";
        String question = "";
    }
}
