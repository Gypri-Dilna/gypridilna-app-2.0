package cz.gypri.dilna;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Dimmed camera overlay with a rounded viewfinder window and corner brackets. */
public class ScannerOverlayView extends View {
    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();
    private final Path scrimPath = new Path();
    private final Path cornerPath = new Path();
    private final float density;
    private int frameColor = Color.parseColor("#3AA398");
    private float pulse = 0f;
    private ValueAnimator pulseAnimator;

    public ScannerOverlayView(Context context) { this(context, null); }

    public ScannerOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        scrimPaint.setColor(Color.parseColor("#8C000000"));
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(4f * density);
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);
        cornerPaint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** Viewfinder rectangle in view coordinates. */
    public RectF getFrame() { return frame; }

    /** Briefly highlights the frame (success / error feedback). */
    public void flash(int color) {
        frameColor = color;
        if (pulseAnimator != null) pulseAnimator.cancel();
        pulseAnimator = ValueAnimator.ofFloat(1f, 0f);
        pulseAnimator.setDuration(700);
        pulseAnimator.setInterpolator(new DecelerateInterpolator());
        pulseAnimator.addUpdateListener(a -> { pulse = (float) a.getAnimatedValue(); invalidate(); });
        pulseAnimator.start();
    }

    public void setFrameColor(int color) {
        frameColor = color;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float size = Math.min(w, h) * 0.68f;
        float cx = w / 2f;
        float cy = h * 0.42f;
        frame.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f);

        float r = 22f * density;
        scrimPath.reset();
        scrimPath.setFillType(Path.FillType.EVEN_ODD);
        scrimPath.addRect(0, 0, w, h, Path.Direction.CW);
        scrimPath.addRoundRect(frame, r, r, Path.Direction.CW);

        float len = 34f * density;
        cornerPath.reset();
        // top-left
        cornerPath.moveTo(frame.left, frame.top + len);
        cornerPath.lineTo(frame.left, frame.top + r);
        cornerPath.quadTo(frame.left, frame.top, frame.left + r, frame.top);
        cornerPath.lineTo(frame.left + len, frame.top);
        // top-right
        cornerPath.moveTo(frame.right - len, frame.top);
        cornerPath.lineTo(frame.right - r, frame.top);
        cornerPath.quadTo(frame.right, frame.top, frame.right, frame.top + r);
        cornerPath.lineTo(frame.right, frame.top + len);
        // bottom-right
        cornerPath.moveTo(frame.right, frame.bottom - len);
        cornerPath.lineTo(frame.right, frame.bottom - r);
        cornerPath.quadTo(frame.right, frame.bottom, frame.right - r, frame.bottom);
        cornerPath.lineTo(frame.right - len, frame.bottom);
        // bottom-left
        cornerPath.moveTo(frame.left + len, frame.bottom);
        cornerPath.lineTo(frame.left + r, frame.bottom);
        cornerPath.quadTo(frame.left, frame.bottom, frame.left, frame.bottom - r);
        cornerPath.lineTo(frame.left, frame.bottom - len);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawPath(scrimPath, scrimPaint);
        cornerPaint.setColor(frameColor);
        cornerPaint.setStrokeWidth((4f + 2f * pulse) * density);
        canvas.drawPath(cornerPath, cornerPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (pulseAnimator != null) pulseAnimator.cancel();
        super.onDetachedFromWindow();
    }
}
