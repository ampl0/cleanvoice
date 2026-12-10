package app.cleanvoice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * Waveform display with three modes:
 *  - full data (editor): grey original under green cleaned, playhead + dimmed remainder
 *  - peaks only (library rows): precomputed per-bin amplitudes drawn as bars
 * Supports tap/drag seeking via {@link OnSeekListener}.
 */
public final class WaveformView extends View {
    public interface OnSeekListener {
        void onSeek(float fraction);
    }

    private float[] original;
    private float[] cleaned;
    private float[] peaks;        // per-bin amplitude 0..1 (rows)
    private float[] cleanedPeaks; // unused in rows; kept for symmetry
    private float progress = -1f; // 0..1, -1 = no playback position shown
    private OnSeekListener seekListener;
    private boolean interactive;

    private final Paint origPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cleanPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        dimPaint.setColor(0x66FFFFFF);
        playheadPaint.setColor(0xFF0B7A55);
        playheadPaint.setStrokeWidth(dp(2.5f));
        linePaint.setColor(0xFFDCE5DF);
        linePaint.setStrokeWidth(dp(1f));
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setOnSeekListener(OnSeekListener listener) {
        this.seekListener = listener;
        this.interactive = listener != null;
        setEnabled(interactive);
    }

    public void setData(float[] original, float[] cleaned) {
        this.original = original;
        this.cleaned = cleaned;
        this.peaks = null;
        this.progress = -1f;
        invalidate();
    }

    public void setPeaks(float[] peaks) {
        this.peaks = peaks;
        this.original = null;
        this.cleaned = null;
        this.progress = -1f;
        invalidate();
    }

    public void setProgress(float fraction) {
        this.progress = fraction;
        invalidate();
    }

    public void clear() {
        original = null;
        cleaned = null;
        peaks = null;
        progress = -1f;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!interactive || getWidth() <= 0) return super.onTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_DOWN
                || event.getAction() == MotionEvent.ACTION_MOVE) {
            float fraction = Math.max(0f, Math.min(1f, event.getX() / getWidth()));
            if (seekListener != null) seekListener.onSeek(fraction);
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        canvas.drawLine(0, h / 2f, w, h / 2f, linePaint);
        if (peaks != null && peaks.length > 0) {
            drawBars(canvas, peaks, w, h);
            return;
        }
        drawWave(canvas, original, origPaint, w, h);
        drawWave(canvas, cleaned, cleanPaint, w, h);
        if (progress >= 0f && (original != null || cleaned != null)) {
            float x = progress * w;
            canvas.drawRect(x, 0, w, h, dimPaint);
            canvas.drawLine(x, 0, x, h, playheadPaint);
        }
    }

    private void drawBars(Canvas canvas, float[] data, float w, float h) {
        float mid = h / 2f;
        float amp = h * 0.46f;
        int cols = Math.max(1, (int) w);
        float barW = Math.max(1f, w / cols);
        for (int x = 0; x < cols; x++) {
            int idx = (int) ((double) x * data.length / cols);
            float v = Math.max(0.02f, Math.min(1f, data[idx]));
            canvas.drawLine(x + barW / 2f, mid - v * amp, x + barW / 2f, mid + v * amp, origPaint);
        }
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
