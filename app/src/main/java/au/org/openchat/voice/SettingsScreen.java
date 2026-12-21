package au.org.openchat.voice;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class SettingsScreen {
    static final int METER_PERMISSION = 18;
    private final CaptureSettings captureSettings;
    private final BackupControls backups;
    private boolean foreground = true;
    private final Ui.Stepper temperature;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;

    private final Activity activity;
    private final Ui ui;
    private final Router router;
    private final ExecutorService workers;
    private final AppStore store;
    private final String activeApiKey;
    private final BiConsumer<Config, String> saved;
    private final Consumer<String> preview;
    private final ScrollView scroll;
    private final LinearLayout page;
    private final TextView feedback;
    private final Button saveButton, previewButton, backButton, saveSlotButton, loadSlotButton;
    private final EditText key, chat, chatRoute, stt, language, tts, ttsRoute, voice, instructions,
            format, pcmRate, prompt, summaryPrompt, summaryThreshold, keepRecent;
    private final Switch readAloud, autoSummarize;
    private final Router.RequestScope scope = new Router.RequestScope();
    private final Map<Router.Catalog, List<Model>> catalogs = new LinkedHashMap<>();
    private AlertDialog picker;
    private boolean closing, saving, loading;

    SettingsScreen(Activity activity, Ui ui, Router router, ExecutorService workers,
            ExecutorService microphone, AppStore store,
            Config config, String apiKey, BiConsumer<Config, String> saved, Runnable back,
            Consumer<String> preview, String draft, Consumer<Backup> restored) {
        this.activity = activity;
        this.ui = ui;
        this.router = router;
        this.workers = workers;
        this.store = store;
        this.activeApiKey = apiKey;
        this.saved = saved;
        this.preview = preview;
        page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(22));
        page.setFocusableInTouchMode(true);
        scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(page, new ScrollView.LayoutParams(MATCH, WRAP));

        LinearLayout header = ui.row();
        TextView title = ui.title("Settings", 24, Ui.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        backButton = ui.button("Back", false, back);
        header.addView(backButton, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(header);

        section("Presets");
        LinearLayout presets = ui.row();
        saveSlotButton = ui.button("Save to slot", false, this::saveToSlot);
        loadSlotButton = ui.button("Load slot", false, this::loadFromSlot);
        presets.addView(saveSlotButton, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams loadSlotLayout = new LinearLayout.LayoutParams(0, WRAP, 1);
        loadSlotLayout.leftMargin = ui.dp(8);
        presets.addView(loadSlotButton, loadSlotLayout);
        page.addView(presets, ui.spaced(MATCH, WRAP, 0, 4, 0, 0));
        help("Slots save models, prompts, temperature, summary and speech settings. Recording, hands-free and text size apply across slots.");

        section("OpenRouter");
        key = field("API key", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, apiKey);
        key.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        help("The OpenRouter key applies to every preset and is used for transcription, chat and speech.");

        section("Chat");
        chat = model("Chat model", config.chatModel, Router.Catalog.CHAT);
        chatRoute = field("Chat route", "Automatic", TEXT, config.chatRoute);
        prompt = field("System prompt", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                config.systemPrompt);
        prompt.setMinLines(2);
        prompt.setMaxLines(5);

        temperature = ui.new Stepper(page, "Temperature", config.temperatureTenths, 0, 20, 1,
                Config.MODEL_DEFAULT, n -> n == Config.MODEL_DEFAULT ? "Model default" : n / 10 + "." + n % 10);

        section("Conversation summary");
        autoSummarize = new Switch(activity);
        autoSummarize.setText("Summarise older messages automatically");
        autoSummarize.setTextSize(ui.sp(16));
        autoSummarize.setTextColor(Ui.TEXT);
        autoSummarize.setChecked(config.autoSummarize);
        autoSummarize.setMinHeight(ui.dp(48));
        page.addView(autoSummarize, new LinearLayout.LayoutParams(MATCH, WRAP));
        summaryPrompt = field("Summarisation prompt", "Use the built-in prompt",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, config.summaryPrompt);
        summaryPrompt.setMinLines(2);
        summaryPrompt.setMaxLines(5);
        summaryThreshold = field("Message threshold", Integer.toString(Config.DEFAULT_SUMMARY_THRESHOLD),
                InputType.TYPE_CLASS_NUMBER, Integer.toString(config.summaryThreshold));
        help("Summarises before the next reply once the threshold is exceeded. Your messages and replies each count.");
        keepRecent = field("Recent messages to keep", Integer.toString(Config.DEFAULT_KEEP_RECENT),
                InputType.TYPE_CLASS_NUMBER, Integer.toString(config.keepRecent));
        help("These messages are sent verbatim after the summary. Enter 0 to send only the summary and your new message.");

        section("Transcription");
        stt = model("Transcription model", config.sttModel, Router.Catalog.TRANSCRIPTION);
        language = field("Language code", "Auto-detect", TEXT, config.language);

        section("Speech");
        tts = model("Speech model", config.ttsModel, Router.Catalog.SPEECH);
        ttsRoute = field("Speech route", "Automatic", TEXT, config.ttsRoute);
        voice = field("Voice ID", "Provider default", TEXT, config.voice);
        format = field("Audio format", "pcm, mp3 or wav", TEXT, config.audioFormat);
        pcmRate = field("PCM sample rate in Hz", "24000", InputType.TYPE_CLASS_NUMBER,
                Integer.toString(config.pcmRate));
        Button options = ui.button("Browse speech routes, voices and formats", false, this::speechOptions);
        page.addView(options, ui.spaced(MATCH, WRAP, 0, 8, 0, 0));
        instructions = field("Delivery instructions", "Optional tone, pace or emotion",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, config.instructions);
        instructions.setMaxLines(4);

        readAloud = new Switch(activity);
        readAloud.setText("Read chat replies aloud");
        readAloud.setTextSize(ui.sp(16));
        readAloud.setTextColor(Ui.TEXT);
        readAloud.setChecked(config.speakReplies);
        readAloud.setMinHeight(ui.dp(48));
        page.addView(readAloud, ui.spaced(MATCH, WRAP, 0, 8, 0, 0));
        help("Hands-free always speaks replies so you can continue without tapping the screen.");

        captureSettings = new CaptureSettings(activity, ui, page, microphone, config);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> captureSettings.updateMeter());
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> captureSettings.updateMeter());

        section("Encrypted backup");
        help("Includes the settings shown here, OpenRouter key, all ten slots, saved chat, summaries and draft. "
                + "Exporting won’t save your edits on this device.");
        backups = new BackupControls(activity, ui, page, workers, store, this::setSaving, restored, () -> {
            JSONObject settings = captureSettings.save(currentSettings());
            String token = currentKey();
            return () -> store.snapshot(settings, token, draft);
        });

        feedback = ui.text("", 14, Ui.MUTED);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        page.addView(feedback, ui.spaced(MATCH, WRAP, 0, 12, 0, 0));
        LinearLayout buttons = ui.row();
        saveButton = ui.button("Save settings", true, () -> save(false));
        previewButton = ui.button("Save and preview", false, () -> save(true));
        buttons.addView(saveButton, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams action = new LinearLayout.LayoutParams(0, WRAP, 1);
        action.leftMargin = ui.dp(8);
        buttons.addView(previewButton, action);
        page.addView(buttons, ui.spaced(MATCH, WRAP, 0, 14, 0, 0));
        page.requestFocus();
    }

    View view() { return scroll; }
    boolean saving() { return saving; }

    void documentResult(int requestCode, int resultCode, Intent data) {
        backups.onResult(requestCode, resultCode, data);
    }

    void setForeground(boolean active) {
        foreground = active;
        captureSettings.setForeground(active && !closing && !saving);
    }
    void meterPermissionResult() { captureSettings.permissionResult(); }

    void close() {
        captureSettings.setForeground(false);
        closing = true;
        backups.close();
        scope.cancel();
        if (picker != null) picker.dismiss();
    }

    private void section(String heading) {
        page.addView(ui.title(heading, 19, Ui.ACCENT), ui.spaced(MATCH, WRAP, 0, 20, 0, 2));
    }

    private void help(String text) {
        page.addView(ui.text(text, 13, Ui.MUTED), ui.spaced(MATCH, WRAP, 0, 5, 0, 1));
    }

    private void label(String text, EditText target) {
        TextView title = ui.text(text, 14, Ui.MUTED);
        target.setId(View.generateViewId());
        title.setLabelFor(target.getId());
        page.addView(title, ui.spaced(MATCH, WRAP, 0, 9, 0, 4));
    }

    private EditText field(String name, String hint, int type, String value) {
        EditText edit = ui.input(hint, type, value);
        label(name, edit);
        page.addView(edit, new LinearLayout.LayoutParams(MATCH, WRAP));
        return edit;
    }

    private EditText model(String name, String value, Router.Catalog catalog) {
        EditText edit = ui.input("author/model", TEXT, value);
        edit.setSingleLine(true);
        label(name, edit);
        LinearLayout row = ui.row();
        row.addView(edit, new LinearLayout.LayoutParams(0, WRAP, 1));
        Button browse = ui.button("Browse", false, () -> browseModels(name, catalog, edit));
        browse.setContentDescription("Browse " + name.toLowerCase(Locale.ROOT) + "s");
        row.addView(browse, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(row);
        return edit;
    }

    private void browseModels(String name, Router.Catalog catalog, EditText field) {
        if (saving || closing) return;
        List<Model> cached = catalogs.get(catalog);
        if (cached != null) {
            pickModels(name, catalog, field, cached);
            return;
        }
        load("Loading OpenRouter models…", () -> {
            JSONArray data = router.models(scope, "", catalog);
            List<Model> models = new ArrayList<>();
            for (int index = 0; index < data.length(); index++) {
                JSONObject entry = data.optJSONObject(index);
                if (entry == null || entry.optString("id").isEmpty()) continue;
                models.add(new Model(entry.optString("id"), entry.optString("name")));
            }
            if (models.isEmpty()) throw new IllegalStateException("The model catalog was empty.");
            return () -> {
                catalogs.put(catalog, models);
                pickModels(name, catalog, field, models);
            };
        });
    }

    private void pickModels(String name, Router.Catalog catalog, EditText target, List<Model> models) {
        LinearLayout layout = ui.column();
        layout.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        EditText filter = ui.input("Search models", TEXT, "");
        filter.setSingleLine(true);
        layout.addView(filter, ui.spaced(MATCH, WRAP, 0, 6, 0, 8));
        ListView items = new ListView(activity);
        layout.addView(items, new LinearLayout.LayoutParams(MATCH, ui.dp(280)));
        ArrayAdapter<Model> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
        items.setAdapter(adapter);
        Runnable applyFilter = () -> {
            String search = value(filter).toLowerCase(Locale.ROOT);
            adapter.clear();
            for (Model model : models) {
                if (model.toString().toLowerCase(Locale.ROOT).contains(search)) adapter.add(model);
            }
        };
        applyFilter.run();
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilter.run(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        picker = new AlertDialog.Builder(activity).setTitle(name).setView(layout)
                .setNegativeButton("Cancel", null).create();
        items.setOnItemClickListener((parent, view, position, id) -> {
            Model selected = adapter.getItem(position);
            if (selected == null) return;
            String previous = value(target);
            target.setText(selected.id);
            picker.dismiss();
            if (previous.equals(selected.id)) return;
            if (catalog == Router.Catalog.CHAT) chatRoute.setText("");
            if (catalog == Router.Catalog.SPEECH) {
                ttsRoute.setText("");
                instructions.setText("");
                voice.setText("");
                format.setText("mp3");
                pcmRate.setText(Integer.toString(Config.DEFAULT_RATE));
                speechOptions();
            }
        });
        picker.show();
    }

    private void speechOptions() {
        String model = value(tts);
        load("Loading speech options…", () -> {
            JSONObject details = router.speechModel(scope, "", model);
            return () -> {
                if (value(tts).equals(model)) pickSpeechRoute(details);
            };
        });
    }

    private void pickSpeechRoute(JSONObject details) {
        JSONArray endpoints = details.optJSONArray("endpoints");
        if (endpoints == null || endpoints.length() == 0) {
            alert("No routes advertised for this model. You can still enter options manually.");
            return;
        }
        List<String> slugs = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        slugs.add("");
        labels.add("Automatic");
        for (int index = 0; index < endpoints.length(); index++) {
            JSONObject endpoint = endpoints.optJSONObject(index);
            if (endpoint == null) continue;
            String slug = endpoint.optString("provider_slug");
            if (slug.isEmpty() || slugs.contains(slug)) continue;
            slugs.add(slug);
            labels.add(endpoint.optString("provider_name", slug) + " · " + slug);
        }
        picker = new AlertDialog.Builder(activity).setTitle("Speech route")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    String route = slugs.get(which);
                    ttsRoute.setText(route);
                    pickSpeechFormat(endpoints, route);
                }).setNegativeButton("Keep current settings", null).show();
    }

    private void pickSpeechFormat(JSONArray endpoints, String route) {
        List<String> formats = parameters(endpoints, route, "", "response_format");
        formats.removeIf(item -> !Arrays.asList("pcm", "mp3", "wav").contains(item));
        if (formats.isEmpty()) {
            pickSpeechVoice(endpoints, route, value(format));
            return;
        }
        picker = new AlertDialog.Builder(activity).setTitle("Audio format")
                .setItems(formats.toArray(new String[0]), (dialog, which) -> {
                    String selected = formats.get(which);
                    format.setText(selected);
                    pickSpeechVoice(endpoints, route, selected);
                }).setNegativeButton("Keep current format", (dialog, which) ->
                        pickSpeechVoice(endpoints, route, value(format))).show();
    }

    private void pickSpeechVoice(JSONArray endpoints, String route, String selectedFormat) {
        List<String> voices = parameters(endpoints, route, selectedFormat, "voice");
        if (voices.isEmpty()) {
            alert("This route does not list voice IDs. Enter a supported voice manually if the model requires one.");
            return;
        }
        picker = new AlertDialog.Builder(activity).setTitle("Voice")
                .setItems(voices.toArray(new String[0]), (dialog, which) -> voice.setText(voices.get(which)))
                .setNegativeButton("Keep current voice", null).show();
    }

    static List<String> parameters(JSONArray endpoints, String route, String selectedFormat, String key) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        for (int index = 0; index < endpoints.length(); index++) {
            JSONObject endpoint = endpoints.optJSONObject(index);
            if (endpoint == null || (!route.isEmpty() && !route.equals(endpoint.optString("provider_slug")))) continue;
            JSONArray output = endpoint.optJSONArray("output_modalities");
            if (output == null) continue;
            for (int mode = 0; mode < output.length(); mode++) {
                JSONObject entry = output.optJSONObject(mode);
                if (entry == null || !"speech".equals(entry.optString("type"))) continue;
                JSONObject params = entry.optJSONObject("supported_parameters");
                if (params == null) continue;
                JSONArray supported = valuesFor(params, "response_format");
                if (!selectedFormat.isEmpty() && supported != null) {
                    boolean match = false;
                    for (int item = 0; item < supported.length(); item++) {
                        if (selectedFormat.equals(supported.optString(item))) match = true;
                    }
                    if (!match) continue;
                }
                JSONArray choices = valuesFor(params, key);
                if (choices == null) continue;
                for (int item = 0; item < choices.length(); item++) {
                    Object value = choices.opt(item);
                    if (value instanceof String && !((String) value).isEmpty()) values.add((String) value);
                }
            }
        }
        return new ArrayList<>(values);
    }

    private static JSONArray valuesFor(JSONObject parameters, String name) {
        JSONObject parameter = parameters.optJSONObject(name);
        return parameter == null ? null : parameter.optJSONArray("values");
    }

    private JSONObject currentSettings() throws JSONException {
        String chatId = modelId(chat, "Chat");
        String sttId = modelId(stt, "Transcription");
        String ttsId = modelId(tts, "Speech");
        String languageCode = value(language).toLowerCase(Locale.ROOT);
        if (!languageCode.isEmpty() && !languageCode.matches("[a-z]{2}")) {
            throw new IllegalArgumentException("Enter a two-letter transcription language code or leave it blank.");
        }
        String audioFormat = value(format).toLowerCase(Locale.ROOT);
        if (!Arrays.asList("pcm", "mp3", "wav").contains(audioFormat)) {
            throw new IllegalArgumentException("Choose pcm, mp3 or wav for speech.");
        }
        int rate = number(pcmRate, 8000, 96000, "PCM sample rate");
        int threshold = number(summaryThreshold, 1, Integer.MAX_VALUE, "Message threshold");
        int recent = number(keepRecent, 0, threshold, "Recent messages to keep");
        return new JSONObject().put("chatModel", chatId).put("chatRoute", value(chatRoute))
                .put("systemPrompt", value(prompt)).put("sttModel", sttId).put("language", languageCode)
                .put("ttsModel", ttsId).put("ttsRoute", value(ttsRoute)).put("voice", value(voice))
                .put("instructions", value(instructions)).put("audioFormat", audioFormat)
                .put("pcmRate", rate).put("temperatureTenths", temperature.value).put("speakReplies", readAloud.isChecked())
                .put("autoSummarize", autoSummarize.isChecked()).put("summaryPrompt", value(summaryPrompt))
                .put("summaryThreshold", threshold).put("keepRecent", recent);
    }

    private String currentKey() {
        String token = value(key);
        if (token.matches("(?s).*\\s.*")) throw new IllegalArgumentException("The API key contains whitespace.");
        return token;
    }

    private void save(boolean playPreview) {
        if (saving) return;
        try {
            JSONObject next = captureSettings.save(currentSettings());
            String token = currentKey();
            if (playPreview && token.isEmpty()) throw new IllegalArgumentException("Add your OpenRouter API key to preview.");
            writeSettings("Saving settings…", "Couldn't save settings.", token, () -> {
                store.saveSettings(next, token);
                return () -> {
                    saved.accept(new Config(next), token);
                    if (playPreview) preview.accept("Hi, this is OpenChat Voice. Your speech model is ready.");
                };
            });
        } catch (Exception failure) {
            alert(failure.getMessage());
        }
    }

    private void saveToSlot() {
        if (saving) return;
        try {
            JSONObject next = currentSettings();
            chooseSlot(true, (slot, previous) -> namePreset(slot, previous, next));
        } catch (Exception failure) {
            alert(failure.getMessage());
        }
    }

    private void loadFromSlot() {
        if (saving) return;
        chooseSlot(false, (slot, preset) -> writeSettings("Loading preset…", "Couldn't load the preset.", "", () -> {
            Config merged = store.activatePreset(preset);
            return () -> {
                Toast.makeText(activity, "Loaded " + preset.name, Toast.LENGTH_SHORT).show();
                saved.accept(merged, activeApiKey);
            };
        }));
    }

    private void chooseSlot(boolean forSaving, BiConsumer<Integer, SettingsPreset> selected) {
        SettingsPreset[] entries = new SettingsPreset[SettingsPreset.SLOT_COUNT];
        List<Integer> slots = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < entries.length; i++) {
            int slot = i + 1;
            String label = "Empty";
            try {
                SettingsPreset preset = store.preset(slot);
                entries[i] = preset;
                if (preset != null) label = preset.name;
            } catch (JSONException | ClassCastException failure) {
                label = "Unreadable";
            }
            if (forSaving || entries[i] != null) {
                slots.add(slot);
                labels.add(slot + " · " + label);
            }
        }
        if (slots.isEmpty()) {
            alert("Save your settings to a slot first.");
            return;
        }
        picker = new AlertDialog.Builder(activity).setTitle(forSaving ? "Save to slot" : "Load slot")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    int slot = slots.get(which);
                    selected.accept(slot, entries[slot - 1]);
                }).setNegativeButton("Cancel", null).show();
    }

    private void namePreset(int slot, SettingsPreset previous, JSONObject next) {
        String defaultName = "Slot " + slot;
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        EditText name = ui.input(defaultName, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                previous == null ? "" : previous.name);
        name.setContentDescription("Preset name");
        name.setSingleLine(true);
        content.addView(name, new LinearLayout.LayoutParams(MATCH, WRAP));
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity).setTitle("Name preset").setView(content)
                .setNegativeButton("Cancel", null);
        if (previous != null) dialog.setMessage("This replaces the preset in slot " + slot + ".");
        picker = dialog.setPositiveButton(previous == null ? "Save preset" : "Replace preset", (ignored, which) -> {
            String entered = value(name);
            String label = entered.isEmpty() ? defaultName : entered;
            writeSettings("Saving preset…", "Couldn't save the preset.", "", () -> {
                store.savePreset(slot, label, next);
                return () -> Toast.makeText(activity, "Saved " + label, Toast.LENGTH_SHORT).show();
            });
        }).show();
    }

    private void writeSettings(String pending, String onError, String token, SettingsWrite write) {
        if (closing || saving) return;
        setSaving(true);
        status(pending, false);
        workers.execute(() -> {
            try {
                Runnable completed = write.apply();
                activity.runOnUiThread(() -> {
                    if (closing) return;
                    setSaving(false);
                    status("", false);
                    completed.run();
                });
            } catch (Exception failure) {
                activity.runOnUiThread(() -> {
                    if (closing) return;
                    setSaving(false);
                    status("", false);
                    alert(onError + " " + MainActivity.message(failure, token));
                });
            }
        });
    }

    private void setSaving(boolean saving) {
        this.saving = saving;
        backups.setEnabled(!saving);
        captureSettings.setForeground(foreground && !closing && !saving);
        backButton.setEnabled(!saving);
        saveButton.setEnabled(!saving);
        previewButton.setEnabled(!saving);
        saveSlotButton.setEnabled(!saving);
        loadSlotButton.setEnabled(!saving);
    }

    private static String modelId(EditText field, String label) {
        String model = value(field);
        if (!model.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._:+-]+")) {
            throw new IllegalArgumentException(label + " model needs an OpenRouter model ID like author/model.");
        }
        return model;
    }

    private static int number(EditText field, int min, int max, String label) {
        try {
            int value = Integer.parseInt(value(field));
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(label + " must be between " + min + " and " + max + ".");
    }

    private static String value(EditText edit) { return edit.getText().toString().trim(); }

    private void alert(String message) {
        picker = new AlertDialog.Builder(activity).setMessage(message)
                .setPositiveButton("OK", null).show();
    }

    private void status(String message, boolean error) {
        feedback.setText(message);
        feedback.setTextColor(error ? Ui.ERROR : Ui.MUTED);
        feedback.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private interface SettingsWrite { Runnable apply() throws Exception; }
    private interface CatalogLoad { Runnable fetch() throws Exception; }

    private void load(String label, CatalogLoad task) {
        if (loading || saving || closing) return;
        loading = true;
        Toast.makeText(activity, label, Toast.LENGTH_SHORT).show();
        workers.execute(() -> {
            try {
                Runnable result = task.fetch();
                activity.runOnUiThread(() -> {
                    if (closing) return;
                    loading = false;
                    if (!saving && (picker == null || !picker.isShowing())) result.run();
                });
            } catch (Exception failure) {
                activity.runOnUiThread(() -> {
                    if (closing) return;
                    loading = false;
                    if (!saving && (picker == null || !picker.isShowing())) alert(MainActivity.message(failure, ""));
                });
            }
        });
    }

    private static final class Model {
        final String id;
        final String label;
        Model(String id, String label) { this.id = id; this.label = label; }
        @Override public String toString() { return label.isEmpty() ? id : label + "\n" + id; }
    }
}
