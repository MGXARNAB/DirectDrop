package com.mgxarnab.directdrop.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.util.UiMotion;

/**
 * Pure-Java Material 3 Expressive morphing-shape loading indicator.
 * Continuously rotates and smoothly morphs across 7 M3 Expressive geometric shapes
 * (SoftBurst -> Cookie9 -> Rounded Pentagon -> Pill -> Sunny -> Clover4 -> Squircle)
 * using an underdamped spring response and zero per-frame allocations.
 */
public final class StatusPillView extends View {
    private static final int SAMPLES = 72;
    private static final int SHAPE_COUNT = 7;

    private static final float[] COS = new float[SAMPLES];
    private static final float[] SIN = new float[SAMPLES];
    private static final float[][] SHAPES = new float[SHAPE_COUNT][SAMPLES];

    static {
        for (int k = 0; k < SAMPLES; k++) {
            double th = (2.0 * Math.PI * k) / SAMPLES;
            COS[k] = (float) Math.cos(th);
            SIN[k] = (float) Math.sin(th);
        }
        buildScallop(SHAPES[0], 10, 0.72, 0.25, 0.65);  // SoftBurst (10-point soft star)
        buildScallop(SHAPES[1], 9, 0.80, 0.16, 0.55);   // Cookie 9-sided
        buildRoundedPolygon(SHAPES[2], 5, 0.36);        // Rounded Pentagon
        buildPill(SHAPES[3], 0.32, 0.56);               // Capsule / Pill
        buildScallop(SHAPES[4], 8, 0.74, 0.23, 0.60);   // Sunny (8-lobed flower)
        buildScallop(SHAPES[5], 4, 0.68, 0.28, 0.58);   // Cookie 4-sided (Clover)
        buildSquircle(SHAPES[6], 3.6, 0.82);            // Rounded Square / Squircle
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private ValueAnimator animator;
    private float globalStep = 0f; // 0 .. SHAPE_COUNT
    private boolean active = false;
    private long stepMs = 1300L;

    public StatusPillView(Context context) {
        super(context);
        init();
    }

    public StatusPillView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public StatusPillView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getContext().getColor(R.color.m3_primary));
    }

    public void setPillColor(int color) {
        if (paint.getColor() != color) {
            paint.setColor(color);
            invalidate();
        }
    }

    public void setRotating(boolean shouldAnimate, long msPerShape) {
        this.active = shouldAnimate;
        this.stepMs = Math.max(420L, msPerShape);
        if (active && isAttachedToWindow() && getVisibility() == VISIBLE && !UiMotion.isReducedMotion(getContext())) {
            startAnim();
        } else {
            stopAnim();
            globalStep = 0f;
            invalidate();
        }
    }

    private void startAnim() {
        long fullCycleMs = stepMs * SHAPE_COUNT;
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, (float) SHAPE_COUNT);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setRepeatMode(ValueAnimator.RESTART);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                globalStep = (float) a.getAnimatedValue();
                invalidate();
            });
        }
        if (animator.getDuration() != fullCycleMs) {
            animator.setDuration(fullCycleMs);
        }
        if (!animator.isRunning()) {
            animator.start();
        }
    }

    public void stopAnim() {
        if (animator != null) {
            animator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (active && getVisibility() == VISIBLE && !UiMotion.isReducedMotion(getContext())) {
            startAnim();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && active && isAttachedToWindow() && !UiMotion.isReducedMotion(getContext())) {
            startAnim();
        } else {
            stopAnim();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE && getVisibility() == VISIBLE && active
                && isAttachedToWindow() && !UiMotion.isReducedMotion(getContext())) {
            startAnim();
        } else {
            stopAnim();
        }
    }

    /** Underdamped M3 Expressive spring step response (snappy morph with slight playful overshoot). */
    private static float springEase(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        // Analytical underdamped spring: zeta = 0.60, wn = 10.5 rad/step
        double zeta = 0.68;
        double wn = 8.2;
        double wd = wn * Math.sqrt(1.0 - zeta * zeta);
        double decay = Math.exp(-zeta * wn * t);
        double val = 1.0 - decay * (Math.cos(wd * t) + (zeta / Math.sqrt(1.0 - zeta * zeta)) * Math.sin(wd * t));
        // Smoothly clamp tail near t=1 so consecutive steps stitch seamlessly with zero jump
        if (t > 0.85f) {
            float blend = (t - 0.85f) / 0.15f;
            val = val * (1.0 - blend) + 1.0 * blend;
        }
        return (float) val;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float maxRadius = Math.min(w, h) * 0.47f;

        if (!active) {
            // Static dot when Offline or Error
            canvas.drawCircle(cx, cy, Math.min(w, h) * 0.26f, paint);
            return;
        }

        if (UiMotion.isReducedMotion(getContext())) {
            // Static soft-burst badge when animations are disabled
            drawMorphedShape(canvas, cx, cy, maxRadius, 0, 0, 0f, 0f);
            return;
        }

        int idxA = ((int) Math.floor(globalStep)) % SHAPE_COUNT;
        if (idxA < 0) idxA += SHAPE_COUNT;
        int idxB = (idxA + 1) % SHAPE_COUNT;
        float localT = globalStep - (float) Math.floor(globalStep);
        float morph = springEase(localT);

        // Signature M3 Expressive rotation: steady continuous spin (50 deg/step) + spring kick (40 deg/step) = 90 deg/step
        float angleDeg = (idxA * 90f) + (localT * 50f) + (morph * 40f);
        drawMorphedShape(canvas, cx, cy, maxRadius, idxA, idxB, morph, angleDeg);
    }

    private void drawMorphedShape(Canvas canvas, float cx, float cy, float maxRadius,
                                  int idxA, int idxB, float morph, float angleDeg) {
        float[] rA = SHAPES[idxA];
        float[] rB = SHAPES[idxB];

        path.rewind();
        for (int k = 0; k < SAMPLES; k++) {
            float r = (rA[k] + (rB[k] - rA[k]) * morph) * maxRadius;
            float x = cx + r * COS[k];
            float y = cy + r * SIN[k];
            if (k == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();

        canvas.save();
        canvas.rotate(angleDeg, cx, cy);
        canvas.drawPath(path, paint);
        canvas.restore();
    }

    private static void buildScallop(float[] out, int lobes, double baseR, double amp, double sharpness) {
        for (int k = 0; k < SAMPLES; k++) {
            double th = (2.0 * Math.PI * k) / SAMPLES;
            double u = 0.5 + 0.5 * Math.cos(lobes * th);
            out[k] = (float) (baseR + amp * Math.pow(u, sharpness));
        }
    }

    private static void buildRoundedPolygon(float[] out, int sides, double cornerRound) {
        double half = Math.PI / sides;
        double outerR = 0.96;
        double rc = outerR * cornerRound;
        double dv = outerR - rc;
        double aOuter = dv * Math.cos(half) + rc;
        double edgeHalf = dv * Math.sin(half);
        double thetaEdgeMax = Math.atan2(edgeHalf, aOuter);
        double twoHalf = 2.0 * half;

        for (int k = 0; k < SAMPLES; k++) {
            double th = (2.0 * Math.PI * k) / SAMPLES;
            double local = ((th + half) % twoHalf);
            if (local < 0.0) local += twoHalf;
            local -= half;
            double al = Math.abs(local);
            double rad;
            if (al <= thetaEdgeMax) {
                rad = aOuter / Math.cos(al);
            } else {
                double phi = half - al;
                double b = dv * Math.cos(phi);
                double disc = Math.max(0.0, b * b - (dv * dv - rc * rc));
                rad = b + Math.sqrt(disc);
            }
            out[k] = (float) rad;
        }
    }

    private static void buildPill(float[] out, double halfLen, double capR) {
        double scale = 0.94 / (halfLen + capR);
        double l = halfLen * scale;
        double r = capR * scale;
        for (int k = 0; k < SAMPLES; k++) {
            double th = (2.0 * Math.PI * k) / SAMPLES;
            double ac = Math.abs(Math.cos(th));
            double as = Math.abs(Math.sin(th));
            double rad;
            if (as > 1e-6 && (ac * r <= as * l)) {
                rad = r / as;
            } else {
                double b = l * ac;
                double disc = Math.max(0.0, b * b - (l * l - r * r));
                rad = b + Math.sqrt(disc);
            }
            out[k] = (float) rad;
        }
    }

    private static void buildSquircle(float[] out, double power, double scale) {
        for (int k = 0; k < SAMPLES; k++) {
            double th = (2.0 * Math.PI * k) / SAMPLES;
            double ac = Math.abs(Math.cos(th));
            double as = Math.abs(Math.sin(th));
            double denom = Math.pow(Math.pow(ac, power) + Math.pow(as, power), 1.0 / power);
            out[k] = (float) (scale / denom);
        }
    }
}
