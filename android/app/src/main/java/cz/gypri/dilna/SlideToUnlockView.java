package cz.gypri.dilna;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;

import androidx.core.content.ContextCompat;

/**
 * Native slide-to-unlock control, styled like the slider in the web app:
 * a dark track, a teal knob with a padlock and a fill that follows the knob.
 * Releasing before the end glides the knob back; reaching the end fires the listener once.
 */
public class SlideToUnlockView extends View {
    public interface OnUnlockListener { void onUnlock(); }

    private static final float THRESHOLD = 0.88f;
    private static final long SETTLE_MS = 450;

    private final float density;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private final RectF fill = new RectF();
    private final RectF border = new RectF();
    private final Drawable lockIcon;
    private final Drawable chevrons;

    private String label = "Potáhněte pro odemčení";
    private float progress = 0f;      // 0..1 knob position
    private float touchOffset = 0f;
    private boolean dragging = false;
    private boolean completed = false;
    private ValueAnimator settleAnimator;
    private OnUnlockListener listener;

    public SlideToUnlockView(Context context) { this(context, null); }

    public SlideToUnlockView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;

        trackPaint.setColor(ContextCompat.getColor(context, R.color.gd_darker));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(density);
        borderPaint.setColor(ContextCompat.getColor(context, R.color.gd_border));
        fillPaint.setColor(ContextCompat.getColor(context, R.color.gd_teal_soft));
        knobPaint.setColor(ContextCompat.getColor(context, R.color.gd_teal));
        textPaint.setColor(ContextCompat.getColor(context, R.color.gd_muted));
        textPaint.setTextSize(15f * getResources().getDisplayMetrics().scaledDensity);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);

        lockIcon = ContextCompat.getDrawable(context, R.drawable.ic_lock_open_dark).mutate();
        chevrons = ContextCompat.getDrawable(context, R.drawable.ic_chevrons).mutate();
        chevrons.setTint(ContextCompat.getColor(context, R.color.gd_border));

        setHapticFeedbackEnabled(true);
        setContentDescription(label);
    }

    public void setOnUnlockListener(OnUnlockListener l) { listener = l; }

    public void setLabel(String text) {
        label = text;
        setContentDescription(text);
        invalidate();
    }

    /** Back to the start (e.g. after a failed unlock). */
    public void reset() {
        completed = false;
        animateTo(0f);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int h = (int) (64 * density);
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec),
                resolveSize(h, heightMeasureSpec));
    }

    private float pad() { return 5f * density; }
    private float knobSize() { return getHeight() - 2 * pad(); }
    private float travel() { return Math.max(1f, getWidth() - 2 * pad() - knobSize()); }
    private float knobLeft() { return pad() + progress * travel(); }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), r = h / 2f;
        track.set(0, 0, w, h);
        canvas.drawRoundRect(track, r, r, trackPaint);

        // Label + chevrons fade out as the knob moves.
        int alpha = (int) (255 * Math.max(0f, 1f - progress * 1.8f));
        if (alpha > 0) {
            textPaint.setAlpha(alpha);
            float textX = (pad() + knobSize() + w) / 2f;
            float textY = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f;
            canvas.drawText(label, textX, textY, textPaint);
        }

        float kl = knobLeft(), ks = knobSize();
        if (progress > 0f) {
            fill.set(pad(), pad(), kl + ks, pad() + ks);
            canvas.drawRoundRect(fill, ks / 2f, ks / 2f, fillPaint);
        }

        border.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density);
        canvas.drawRoundRect(border, r, r, borderPaint);

        float cx = kl + ks / 2f, cy = pad() + ks / 2f;
        canvas.drawCircle(cx, cy, ks / 2f, knobPaint);
        int icon = (int) (ks * 0.42f);
        lockIcon.setBounds((int) (cx - icon / 2f), (int) (cy - icon / 2f), (int) (cx + icon / 2f), (int) (cy + icon / 2f));
        lockIcon.draw(canvas);

        if (alpha > 0) {
            int cs = (int) (ks * 0.4f);
            int right = (int) (w - pad() - ks * 0.35f);
            chevrons.setAlpha(alpha);
            chevrons.setBounds(right - cs, (int) (cy - cs / 2f), right, (int) (cy + cs / 2f));
            chevrons.draw(canvas);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (completed || !isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float kl = knobLeft();
                // Grab only on (or near) the knob, like a real slider.
                if (e.getX() < kl - 12 * density || e.getX() > kl + knobSize() + 12 * density) return false;
                if (settleAnimator != null) settleAnimator.cancel();
                dragging = true;
                touchOffset = e.getX() - kl;
                getParent().requestDisallowInterceptTouchEvent(true);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) return false;
                float p = (e.getX() - touchOffset - pad()) / travel();
                progress = Math.max(0f, Math.min(1f, p));
                invalidate();
                if (progress >= THRESHOLD) complete();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) return false;
                dragging = false;
                if (!completed) animateTo(0f);
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    private void complete() {
        if (completed) return;
        completed = true;
        dragging = false;
        performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.LONG_PRESS);
        animateTo(1f);
        if (listener != null) listener.onUnlock();
    }

    private void animateTo(float target) {
        if (settleAnimator != null) settleAnimator.cancel();
        settleAnimator = ValueAnimator.ofFloat(progress, target);
        settleAnimator.setDuration(SETTLE_MS);
        // Same easing as the web slider: quick start, soft landing, no overshoot.
        settleAnimator.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        settleAnimator.addUpdateListener(a -> { progress = (float) a.getAnimatedValue(); invalidate(); });
        settleAnimator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (settleAnimator != null) settleAnimator.cancel();
        super.onDetachedFromWindow();
    }
}
