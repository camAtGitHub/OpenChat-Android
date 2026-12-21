package au.org.openchat.voice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class LevelMeter extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private double input, ambient, activation;

    LevelMeter(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void show(double input, double ambient, double activation) {
        this.input = input;
        this.ambient = ambient;
        this.activation = activation;
        invalidate();
    }

    // Use a shared logarithmic scale so room noise and speech are both visible.
    private float x(double rms) {
        double fraction = Math.log(Math.max(16, rms) / 16) / Math.log(2048);
        return 2 * dp + (getWidth() - 4 * dp) * (float) Math.min(1, fraction);
    }

    @Override protected void onDraw(Canvas canvas) {
        float y = getHeight() / 2f;
        paint.setColor(Ui.PANEL);
        canvas.drawRoundRect(0, y - 6 * dp, getWidth(), y + 6 * dp, 6 * dp, 6 * dp, paint);
        if (activation == 0) return;
        paint.setColor(Ui.ACCENT);
        canvas.drawRoundRect(0, y - 6 * dp, x(input), y + 6 * dp, 6 * dp, 6 * dp, paint);
        paint.setColor(Ui.MUTED);
        canvas.drawCircle(x(ambient), y + 11 * dp, 3 * dp, paint);
        paint.setColor(Ui.TEXT);
        paint.setStrokeWidth(2 * dp);
        canvas.drawLine(x(activation), y - 12 * dp, x(activation), y + 8 * dp, paint);
    }
}
