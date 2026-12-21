package au.org.openchat.voice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class RecordingRing extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float remaining = 1;

    RecordingRing(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3 * getResources().getDisplayMetrics().density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
    }

    void update(float fraction) {
        remaining = fraction;
        setVisibility(VISIBLE);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float pad = paint.getStrokeWidth();
        paint.setColor(Ui.USER);
        canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f - pad, paint);
        paint.setColor(remaining < 0.1f ? Ui.ERROR : Ui.ACCENT);
        canvas.drawArc(pad, pad, getWidth() - pad, getHeight() - pad, -90, 360 * remaining, false, paint);
    }
}
