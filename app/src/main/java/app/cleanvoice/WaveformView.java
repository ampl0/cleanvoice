package app.cleanvoice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Peak waveform: grey original underneath, green cleaned on top when available. */
public final class WaveformView extends View {
    private float[] original;
    private float[] cleaned;
    private final Paint origPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cleanPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public WaveformView(Context context) {
        super(context);
        init();
    }

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        origPaint.setColor(0xFF9DB4A8);
        origPaint.setStrokeWidth(dp(2f));
        cleanPaint.setColor(0xFF0E9F6E);
        cleanPaint.setStrokeWidth(dp(2f));
        linePaint.setColor(0xFFDCE5DF);
        linePaint.setStrokeWidth(dp(1f));
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setData(float[] original, float[] cleaned) {
        this.original = original;
        this.cleaned = cleaned;
        invalidate();
    }

    public void clear() {
        original = null;
        cleaned = null;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.drawLine(0, h / 2f, w, h / 2f, linePaint);
        drawWave(canvas, original, origPaint, w, h);
        drawWave(canvas, cleaned, cleanPaint, w, h);
    }

    private void drawWave(Canvas canvas, float[] data, Paint paint, float w, float h) {
        if (data == null || data.length == 0) return;
        float mid = h / 2f;
        float amp = h * 0.46f;
        int cols = Math.max(1, (int) w);
        for (int x = 0; x < cols; x++) {
            int from = (int) ((double) x * data.length / cols);
            int to = Math.max(from + 1, (int) ((double) (x + 1) * data.length / cols));
            float mn = Float.POSITIVE_INFINITY;
            float mx = Float.NEGATIVE_INFINITY;
            for (int i = from; i < to && i < data.length; i++) {
                float v = data[i];
                if (v < mn) mn = v;
                if (v > mx) mx = v;
            }
            if (mn == Float.POSITIVE_INFINITY) continue;
            float y1 = mid - mx * amp;
            float y2 = mid - mn * amp;
            canvas.drawLine(x, y1, x, Math.max(y2, y1 + 1f), paint);
        }
    }
}
