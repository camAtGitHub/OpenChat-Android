package au.org.openchat.voice;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;

import org.json.JSONException;
import org.json.JSONObject;

/** Application-wide controls. The meter owns the mic only while visible in the foreground. */
final class CaptureSettings {
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private final Activity activity;
    private final Ui ui;
    private final ExecutorService microphone;
    private final LevelMeter meter;
    private final TextView state;
    private final Button toggle;
    private final Duration limit, idle;
    private final Ui.Stepper pause, size;
    private volatile int sensitivity;
    private MicCapture monitor;
    private boolean foreground = true, paused, requesting;
    private final Rect visible = new Rect();

    CaptureSettings(Activity activity, Ui ui, LinearLayout page, ExecutorService microphone, Config config) {
        this.activity = activity;
        this.ui = ui;
        this.microphone = microphone;
        sensitivity = config.sensitivity;

        heading(page, "Recording");
        limit = new Duration(page, "Recording limit", config.limitSeconds, Config.MAX_LIMIT,
                new int[]{30, 60, 120, 300, 600});
        hint(page, "Manual and hands-free recordings send automatically when the ring runs out.");

        heading(page, "Hands-free");
        LinearLayout top = ui.row();
        state = ui.text("Microphone level", 14, Ui.MUTED);
        top.addView(state, new LinearLayout.LayoutParams(0, WRAP, 1));
        toggle = ui.button("Test mic", false, this::toggleMeter);
        top.addView(toggle, ui.spaced(WRAP, WRAP, 8, 0, 0, 0));
        page.addView(top);
        meter = new LevelMeter(activity);
        page.addView(meter, ui.spaced(MATCH, ui.dp(36), 0, 4, 0, 0));
        hint(page, "The dot marks room noise. Set the white line above the dot so your voice crosses it. "
                + "This live test stays on your phone.");
        SeekBar slider = new SeekBar(activity);
        slider.setContentDescription("Microphone sensitivity");
        slider.setMax(100);
        slider.setProgress(sensitivity);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                sensitivity = value;
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        page.addView(slider, ui.spaced(MATCH, ui.dp(48), 0, 4, 0, 0));
        LinearLayout ends = ui.row();
        ends.addView(ui.text("Less sensitive", 13, Ui.MUTED), new LinearLayout.LayoutParams(0, WRAP, 1));
        TextView high = ui.text("More sensitive", 13, Ui.MUTED);
        high.setGravity(Gravity.END);
        ends.addView(high, new LinearLayout.LayoutParams(0, WRAP, 1));
        page.addView(ends);
        pause = ui.new Stepper(page, "Thinking pause", config.pauseMs, 1000, 30000, 1000,
                Config.DEFAULT_PAUSE, ms -> ms % 1000 == 0 ? (ms / 1000) + " s" : (ms / 1000.0) + " s");
        hint(page, "How long you can pause mid-thought before your message sends.");
        idle = new Duration(page, "Listening timeout", config.idleSeconds, Config.MAX_IDLE,
                new int[]{12, 30, 60, 120, 300, 600});
        hint(page, "Stops hands-free without sending if no one starts speaking.");

        heading(page, "Appearance");
        size = ui.new Stepper(page, "Text size", config.textPercent, 80, 150, 10, 100, n -> n + "%");
        TextView sample = ui.text("At 100%, text follows your phone’s settings.", 16, Ui.MUTED);
        page.addView(sample, ui.spaced(MATCH, WRAP, 0, 6, 0, 4));
        size.onChange = () -> sample.setTextSize(16 * size.value / 100f);
    }

    private void heading(LinearLayout page, String text) {
        page.addView(ui.title(text, 19, Ui.ACCENT), ui.spaced(MATCH, WRAP, 0, 20, 0, 2));
    }

    private void hint(LinearLayout page, String text) {
        page.addView(ui.text(text, 13, Ui.MUTED), ui.spaced(MATCH, WRAP, 0, 5, 0, 1));
    }

    JSONObject save(JSONObject settings) throws JSONException {
        return settings.put("limitSeconds", limit.seconds()).put("idleSeconds", idle.seconds())
                .put("pauseMs", pause.value).put("sensitivity", sensitivity).put("textPercent", size.value);
    }

    private boolean allowed() {
        return activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void toggleMeter() {
        if (requesting) return;
        paused = monitor != null;
        if (!paused && !allowed()) {
            requesting = true;
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, SettingsScreen.METER_PERMISSION);
        } else updateMeter();
    }

    void permissionResult() {
        requesting = false;
        paused = !allowed();
        updateMeter();
        if (paused) state.setText("Microphone access needed");
    }

    void setForeground(boolean active) {
        foreground = active;
        updateMeter();
    }

    void updateMeter() {
        if (!foreground || paused || requesting || !meter.getGlobalVisibleRect(visible)
                || visible.height() < meter.getHeight() / 2 || !allowed()) {
            if (monitor != null) {
                monitor.cancel();
                monitor = null;
                meter.show(0, 0, 0);
                state.setText("Microphone level");
                toggle.setText("Test mic");
            }
            return;
        }
        if (monitor != null) return;
        MicCapture current = new MicCapture();
        monitor = current;
        toggle.setText("Stop test");
        state.setText("Starting microphone…");
        microphone.execute(() -> current.monitor(() -> sensitivity, new MicCapture.Meter() {
            private String last = "";
            @Override public void levels(double input, double noise, double threshold, boolean speaking) {
                activity.runOnUiThread(() -> {
                    if (monitor != current) return;
                    meter.show(input, noise, threshold);
                    String next = speaking ? "Speech detected" : "Listening for speech";
                    if (!next.equals(last)) {
                        state.setText(next);
                        last = next;
                    }
                });
            }
            @Override public void failed(String message) {
                activity.runOnUiThread(() -> {
                    if (monitor != current) return;
                    paused = true;
                    updateMeter();
                    state.setText(message);
                });
            }
        }));
    }

    private final class Duration {
        final Button button;
        final EditText custom;
        final String title;
        final int max;
        int selected;

        Duration(LinearLayout page, String title, int initial, int max, int[] presets) {
            this.title = title;
            this.max = max;
            page.addView(ui.text(title, 14, Ui.MUTED), ui.spaced(MATCH, WRAP, 0, 12, 0, 4));
            button = ui.button("", false, () -> open(presets));
            button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            page.addView(button, new LinearLayout.LayoutParams(MATCH, WRAP));
            String label = title + " in seconds (1–" + max + ")";
            custom = ui.input(label, InputType.TYPE_CLASS_NUMBER, Integer.toString(initial));
            custom.setContentDescription(label);
            page.addView(custom, ui.spaced(MATCH, WRAP, 0, 5, 0, 0));
            int preset = 0;
            for (int n : presets) if (n == initial) preset = n;
            select(preset);
        }

        private void open(int[] presets) {
            PopupMenu menu = new PopupMenu(activity, button);
            for (int n : presets) menu.getMenu().add(0, n, 0, format(n));
            menu.getMenu().add(0, 0, 0, "Custom");
            menu.setOnMenuItemClickListener(item -> {
                select(item.getItemId());
                if (selected == 0) {
                    custom.requestFocus();
                    custom.selectAll();
                }
                return true;
            });
            menu.show();
        }

        private String format(int n) {
            if (n == 0) return "Custom (seconds)";
            if (n < 60) return n + " seconds";
            return n == 60 ? "1 minute" : n / 60 + " minutes";
        }

        private void select(int n) {
            selected = n;
            button.setText(format(n) + "   ▾");
            button.setContentDescription(title + ", " + format(n));
            custom.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        }

        int seconds() {
            if (selected != 0) return selected;
            try {
                int n = Integer.parseInt(custom.getText().toString().trim());
                if (n >= 1 && n <= max) return n;
            } catch (NumberFormatException ignored) {}
            throw new IllegalArgumentException(title + " must be between 1 and " + max + " seconds.");
        }
    }
}
