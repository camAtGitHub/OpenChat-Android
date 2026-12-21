package au.org.openchat.voice;

import android.app.Activity;
import java.util.function.IntFunction;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BACKGROUND = 0xff101820;
    static final int PANEL = 0xff1a2732;
    static final int USER = 0xff203a41;
    static final int TEXT = 0xffecf3f4;
    static final int MUTED = 0xffa9bbc2;
    static final int ACCENT = 0xff73e0c2;
    static final int DARK = 0xff101f22;
    static final int ERROR = 0xffffb09f;

    private final Activity activity;
    int textPercent = 100;
    float sp(int size) { return size * textPercent / 100f; }

    Ui(Activity activity) { this.activity = activity; }

    int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    TextView text(String value, int size, int colour) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTextColor(colour);
        text.setTextSize(sp(size));
        return text;
    }

    TextView title(String value, int size, int colour) {
        TextView text = text(value, size, colour);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    Button button(String label, boolean primary, Runnable action) {
        Button button = new Button(activity);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(sp(14));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(5), dp(12), dp(5));
        button.setStateListAnimator(null);
        int foreground = primary ? DARK : TEXT;
        button.setTextColor(new ColorStateList(
                new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                new int[]{primary ? 0xff355d56 : 0xff71828a, foreground}));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x308faea9),
                rounded(primary ? ACCENT : PANEL, 14), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    EditText input(String hint, int type, String value) {
        EditText edit = new EditText(activity);
        edit.setTextSize(sp(16));
        edit.setTextColor(TEXT);
        edit.setHintTextColor(MUTED);
        edit.setHint(hint);
        edit.setInputType(type);
        edit.setText(value);
        edit.setBackground(rounded(PANEL, 14));
        edit.setMinHeight(dp(48));
        edit.setPadding(dp(13), dp(10), dp(13), dp(10));
        return edit;
    }

    final class Stepper {
        int value;
        Runnable onChange;

        Stepper(LinearLayout parent, String name, int initial, int min, int max, int step,
                int defaultValue, IntFunction<String> format) {
            value = initial;
            parent.addView(text(name, 14, MUTED), spaced(-1, -2, 0, 12, 0, 4));
            LinearLayout controls = row();
            Button minus = button("−", false, () -> {});
            Button plus = button("+", false, () -> {});
            Button reset = button("Reset", false, () -> {});
            TextView display = title("", 16, TEXT);
            display.setGravity(Gravity.CENTER);
            display.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
            minus.setContentDescription("Decrease " + name);
            plus.setContentDescription("Increase " + name);
            reset.setContentDescription("Reset " + name);
            controls.addView(minus, spaced(dp(48), -2, 0, 0, 0, 0));
            controls.addView(display, new LinearLayout.LayoutParams(0, -2, 1));
            controls.addView(plus, spaced(dp(48), -2, 0, 0, 0, 0));
            controls.addView(reset, spaced(-2, -2, 8, 0, 0, 0));
            parent.addView(controls);
            Runnable refresh = () -> {
                display.setText(format.apply(value));
                minus.setEnabled(value > min || value == Config.MODEL_DEFAULT);
                plus.setEnabled(value < max);
                reset.setEnabled(value != defaultValue);
                if (onChange != null) onChange.run();
            };
            minus.setOnClickListener(v -> {
                value = value == Config.MODEL_DEFAULT ? 10 : Math.max(min, (value - 1) / step * step);
                refresh.run();
            });
            plus.setOnClickListener(v -> {
                value = value == Config.MODEL_DEFAULT ? 10 : Math.min(max, (value / step + 1) * step);
                refresh.run();
            });
            reset.setOnClickListener(v -> {
                value = defaultValue;
                refresh.run();
            });
            refresh.run();
        }
    }

    GradientDrawable rounded(int colour, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(colour);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    LinearLayout.LayoutParams spaced(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }
}
