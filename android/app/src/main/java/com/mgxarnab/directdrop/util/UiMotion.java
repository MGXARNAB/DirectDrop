package com.mgxarnab.directdrop.util;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Build;
import android.provider.Settings;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ProgressBar;
import java.util.Locale;
import java.util.WeakHashMap;

public final class UiMotion {
    public static final float STIFFNESS_SPATIAL_FAST = 700f;
    public static final float DAMPING_SPATIAL_FAST = 0.62f;
    public static final float STIFFNESS_SPATIAL_DEFAULT = 380f;
    public static final float DAMPING_SPATIAL_DEFAULT = 0.74f;
    public static final float STIFFNESS_NAV = 520f;
    public static final float DAMPING_NAV = 0.74f;

    public interface SpringUpdate {
        void onValue(float value, boolean settled);
    }

    /** Interruptible RK4 spring with proper precision threshold for both normalized (0..1) and pixel values. */
    public static final class SpringAnim {
        private float value;
        private float target;
        private float velocity;
        private final float stiffness;
        private final float damping;
        private final float posEps;
        private final float velEps;
        private final SpringUpdate listener;
        private boolean running;
        private long lastFrameNs;

        private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (!running) return;
                float dt = lastFrameNs == 0L ? 0.016f : Math.min(0.032f, (frameTimeNanos - lastFrameNs) / 1_000_000_000f);
                lastFrameNs = frameTimeNanos;
                step(dt);
                if (running) Choreographer.getInstance().postFrameCallback(this);
            }
        };

        public SpringAnim(float initialValue, float stiffness, float dampingRatio, SpringUpdate listener) {
            this(initialValue, stiffness, dampingRatio, 0.0008f, listener);
        }

        public SpringAnim(float initialValue, float stiffness, float dampingRatio, float epsilon, SpringUpdate listener) {
            this.value = initialValue;
            this.target = initialValue;
            this.stiffness = stiffness;
            this.damping = 2f * dampingRatio * (float) Math.sqrt(stiffness);
            this.posEps = Math.max(0.0002f, epsilon);
            this.velEps = this.posEps * 8f;
            this.listener = listener;
        }

        public void setImmediate(float v) {
            stop();
            value = v;
            target = v;
            velocity = 0f;
            if (listener != null) listener.onValue(v, true);
        }

        public void animateTo(float nextTarget, boolean reducedMotion) {
            target = nextTarget;
            if (reducedMotion) {
                setImmediate(nextTarget);
                return;
            }
            if (!running) {
                running = true;
                lastFrameNs = 0L;
                Choreographer.getInstance().postFrameCallback(frameCb);
            }
        }

        public void stop() {
            running = false;
            Choreographer.getInstance().removeFrameCallback(frameCb);
        }

        private void step(float dt) {
            float k1x = velocity;
            float k1v = stiffness * (target - value) - damping * velocity;
            float x2 = value + 0.5f * dt * k1x;
            float v2 = velocity + 0.5f * dt * k1v;
            float k2x = v2;
            float k2v = stiffness * (target - x2) - damping * v2;
            float x3 = value + 0.5f * dt * k2x;
            float v3 = velocity + 0.5f * dt * k2v;
            float k3x = v3;
            float k3v = stiffness * (target - x3) - damping * v3;
            float x4 = value + dt * k3x;
            float v4 = velocity + dt * k3v;
            float k4x = v4;
            float k4v = stiffness * (target - x4) - damping * v4;

            value += (dt / 6f) * (k1x + 2f * k2x + 2f * k3x + k4x);
            velocity += (dt / 6f) * (k1v + 2f * k2v + 2f * k3v + k4v);

            if (Math.abs(target - value) < posEps && Math.abs(velocity) < velEps) {
                value = target;
                velocity = 0f;
                running = false;
                if (listener != null) listener.onValue(value, true);
                return;
            }
            if (listener != null) listener.onValue(value, false);
        }
    }

    private static final WeakHashMap<ProgressBar, ObjectAnimator> PROGRESS_ANIMS = new WeakHashMap<>();
    private static final WeakHashMap<View, SpringAnim> TAB_SPRINGS = new WeakHashMap<>();
    private static volatile long reducedMotionCachedAtMs = 0L;
    private static volatile boolean reducedMotionCached = false;

    private UiMotion() {}

    public static void invalidateMotionCache() {
        reducedMotionCachedAtMs = 0L;
    }

    public static boolean isReducedMotion(Context ctx) {
        if (ctx == null) return false;
        long now = System.currentTimeMillis();
        if (now - reducedMotionCachedAtMs < 2000L) {
            return reducedMotionCached;
        }
        boolean rm = !PrefsStore.isAnimationsEnabled(ctx);
        if (!rm) {
            try {
                rm = Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0.01f;
            } catch (Exception ignored) {}
        }
        reducedMotionCached = rm;
        reducedMotionCachedAtMs = now;
        return rm;
    }

    /** Tactile M3 Expressive press spring (visibly responsive squish + bouncy rebound). */
    public static void attachPressSpring(View view) {
        if (view == null) return;
        final SpringAnim scaleSpring = new SpringAnim(
                1f, STIFFNESS_SPATIAL_FAST, DAMPING_SPATIAL_FAST, 0.0008f,
                (val, settled) -> {
                    view.setScaleX(val);
                    view.setScaleY(val);
                }
        );
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) return false;
            boolean rm = isReducedMotion(v.getContext());
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) scaleSpring.animateTo(0.94f, rm);
            else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) scaleSpring.animateTo(1f, rm);
            return false;
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                scaleSpring.stop();
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
        });
    }

    /** Expressive staggered home-screen entrance choreography on launch. */
    public static void animateHomeEntrance(View... views) {
        if (views == null || views.length == 0) return;
        View first = null;
        for (View v : views) { if (v != null) { first = v; break; } }
        if (first == null) return;
        if (isReducedMotion(first.getContext())) {
            for (View v : views) {
                if (v == null) continue;
                v.setAlpha(1f);
                v.setTranslationY(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
            return;
        }
        float dy = 24f * first.getResources().getDisplayMetrics().density;
        OvershootInterpolator interp = new OvershootInterpolator(0.85f);
        for (int i = 0; i < views.length; i++) {
            final View v = views[i];
            if (v == null) continue;
            v.animate().cancel();
            v.setAlpha(0f);
            v.setTranslationY(dy);
            v.setScaleX(0.96f);
            v.setScaleY(0.96f);
            v.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(45L + i * 55L)
                    .setDuration(380L)
                    .setInterpolator(interp)
                    .start();
        }
    }

    /** Expressive icon/badge micro-pop (used on active bottom nav icons & hero status changes). */
    public static void popView(View view) {
        if (view == null || isReducedMotion(view.getContext())) return;
        view.animate().cancel();
        view.setScaleX(0.88f);
        view.setScaleY(0.88f);
        view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(300L)
                .setInterpolator(new OvershootInterpolator(2.6f))
                .start();
    }

    /** Subtle M3 Expressive horizontal pill morph while bottom nav indicator glides across tabs. */
    public static void animateNavIndicatorStretch(View pill) {
        if (pill == null || isReducedMotion(pill.getContext())) return;
        pill.animate().cancel();
        pill.setScaleX(1.18f);
        pill.setScaleY(0.92f);
        pill.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .setInterpolator(new OvershootInterpolator(1.6f))
                .start();
    }

    /** Smoothly morphs container height/visibility (e.g. hero card expanding Copy/QR pills). */
    public static void animateLayoutChange(ViewGroup container) {
        if (container == null || isReducedMotion(container.getContext())) return;
        AutoTransition t = new AutoTransition();
        t.setDuration(240L);
        t.setInterpolator(new DecelerateInterpolator(1.8f));
        try {
            TransitionManager.beginDelayedTransition(container, t);
        } catch (Exception ignored) {
        }
    }

    /** Continuous GPU-accelerated breathing halo around the live status dot. */
    public static AnimatorSet startBeaconPulse(View halo, long durationMs) {
        if (halo == null || isReducedMotion(halo.getContext())) {
            if (halo != null) halo.setVisibility(View.INVISIBLE);
            return null;
        }
        halo.setVisibility(View.VISIBLE);
        halo.setScaleX(1f);
        halo.setScaleY(1f);
        halo.setAlpha(0.65f);

        ObjectAnimator sx = ObjectAnimator.ofFloat(halo, View.SCALE_X, 1f, 2.35f);
        ObjectAnimator sy = ObjectAnimator.ofFloat(halo, View.SCALE_Y, 1f, 2.35f);
        ObjectAnimator al = ObjectAnimator.ofFloat(halo, View.ALPHA, 0.65f, 0f);
        sx.setRepeatCount(ValueAnimator.INFINITE);
        sy.setRepeatCount(ValueAnimator.INFINITE);
        al.setRepeatCount(ValueAnimator.INFINITE);

        AnimatorSet set = new AnimatorSet();
        set.playTogether(sx, sy, al);
        set.setDuration(durationMs);
        set.setInterpolator(new DecelerateInterpolator(1.4f));
        set.start();
        return set;
    }

    public static void stopBeaconPulse(AnimatorSet set, View halo) {
        if (set != null) set.cancel();
        if (halo != null) {
            halo.setVisibility(View.INVISIBLE);
            halo.setScaleX(1f);
            halo.setScaleY(1f);
            halo.setAlpha(0f);
        }
    }

    /** Smooth continuous 360-degree spin for the subnet Scan icon while scanning. */
    public static ObjectAnimator startSpin(View icon) {
        if (icon == null || isReducedMotion(icon.getContext())) return null;
        ObjectAnimator spin = ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f);
        spin.setDuration(850L);
        spin.setRepeatCount(ValueAnimator.INFINITE);
        spin.setInterpolator(new LinearInterpolator());
        spin.start();
        return spin;
    }

    public static void stopSpin(ObjectAnimator spin, View icon) {
        if (spin != null) spin.cancel();
        if (icon != null) {
            icon.animate().rotation(0f).setDuration(160L).start();
        }
    }

    public static void animateDialogEnter(View root) {
        if (root == null) return;
        if (isReducedMotion(root.getContext())) {
            root.setAlpha(1f); root.setScaleX(1f); root.setScaleY(1f);
            return;
        }
        root.setAlpha(0f); root.setScaleX(0.90f); root.setScaleY(0.90f);
        SpringAnim s = new SpringAnim(0f, STIFFNESS_SPATIAL_FAST, DAMPING_SPATIAL_DEFAULT, 0.001f, (val, settled) -> {
            root.setAlpha(Math.max(0f, Math.min(1f, val)));
            float sc = 0.90f + 0.10f * val;
            root.setScaleX(sc); root.setScaleY(sc);
        });
        s.animateTo(1f, false);
    }

    public static void animateTabEnter(View view, int direction) {
        if (view == null) return;
        SpringAnim prev = TAB_SPRINGS.remove(view);
        if (prev != null) prev.stop();
        if (isReducedMotion(view.getContext())) {
            view.setAlpha(1f); view.setTranslationX(0f);
            return;
        }
        float offsetPx = direction * 26f * view.getResources().getDisplayMetrics().density;
        view.setAlpha(0f); view.setTranslationX(offsetPx);
        SpringAnim s = new SpringAnim(0f, STIFFNESS_SPATIAL_DEFAULT, DAMPING_SPATIAL_DEFAULT, 0.001f, (val, settled) -> {
            view.setAlpha(Math.max(0f, Math.min(1f, val)));
            view.setTranslationX(offsetPx * (1f - val));
            if (settled) TAB_SPRINGS.remove(view);
        });
        TAB_SPRINGS.put(view, s);
        s.animateTo(1f, false);
    }

    public static void animateListStagger(View row, int index) {
        if (row == null || isReducedMotion(row.getContext()) || index > 8) return;
        float dy = 16f * row.getResources().getDisplayMetrics().density;
        row.setAlpha(0f);
        row.setTranslationY(dy);
        row.animate().alpha(1f).translationY(0f).setStartDelay(index * 36L)
                .setDuration(260L).setInterpolator(new OvershootInterpolator(0.8f)).start();
    }

    public static void animateProgress(ProgressBar pb, int targetThousand) {
        if (pb == null) return;
        int clamped = Math.max(0, Math.min(1000, targetThousand));
        int current = pb.getProgress();
        if (clamped == current) return;
        ObjectAnimator prev = PROGRESS_ANIMS.remove(pb);
        if (prev != null) prev.cancel();
        if (isReducedMotion(pb.getContext()) || Math.abs(clamped - current) < 5) {
            pb.setProgress(clamped);
            return;
        }
        ObjectAnimator anim = ObjectAnimator.ofInt(pb, "progress", current, clamped);
        anim.setDuration(150L);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        PROGRESS_ANIMS.put(pb, anim);
        anim.start();
    }

    @SuppressWarnings("deprecation")
    public static void setupEdgeToEdge(Activity activity, View root) {
        Window window = activity.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            boolean night = (activity.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(night ? 0 : mask, mask);
            }
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0L) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        double v = bytes;
        String[] units = new String[]{"Kb", "Mb", "Gb", "Tb"};
        int idx = -1;
        while (v >= 1024.0 && idx < units.length - 1) { v /= 1024.0; idx++; }
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, units[idx]);
    }

    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0L) return "";
        double bits = bytesPerSec * 8.0;
        if (bits < 1000.0) return String.format(Locale.US, "%.0f b/s", bits);
        String[] units = new String[]{"Kb/s", "Mb/s", "Gb/s", "Tb/s"};
        int idx = -1;
        while (bits >= 1000.0 && idx < units.length - 1) {
            bits /= 1000.0;
            idx++;
        }
        return String.format(Locale.US, bits >= 100.0 ? "%.0f %s" : "%.1f %s", bits, units[idx]);
    }

    public static String formatEta(long remainingBytes, long speedBps) {
        if (remainingBytes <= 0L || speedBps <= 0L) return "";
        long sec = Math.max(1L, remainingBytes / speedBps);
        if (sec < 60L) return sec + "s left";
        long min = sec / 60L;
        long remS = sec % 60L;
        if (min < 60L) return min + "m " + remS + "s left";
        long hr = min / 60L;
        long remM = min % 60L;
        return hr + "h " + remM + "m left";
    }
}
