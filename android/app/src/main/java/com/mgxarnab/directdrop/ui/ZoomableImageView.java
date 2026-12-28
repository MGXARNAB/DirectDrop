package com.mgxarnab.directdrop.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

public final class ZoomableImageView extends ImageView {
    private static final float MAX_SCALE = 5.0f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private float baseScale = 1f;
    private float currentZoom = 1f;
    private float lastX;
    private float lastY;
    private boolean dragging;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    public ZoomableImageView(Context context) {
        super(context);
        init(context);
    }

    public ZoomableImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ZoomableImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context ctx) {
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                float nextZoom = currentZoom * factor;
                if (nextZoom < 1f) {
                    factor = 1f / currentZoom;
                    nextZoom = 1f;
                } else if (nextZoom > MAX_SCALE) {
                    factor = MAX_SCALE / currentZoom;
                    nextZoom = MAX_SCALE;
                }
                currentZoom = nextZoom;
                matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
                clampTranslation();
                setImageMatrix(matrix);
                return true;
            }
        });
        gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (currentZoom > 1.15f) {
                    fitToView();
                } else {
                    float factor = 2.5f / currentZoom;
                    currentZoom = 2.5f;
                    matrix.postScale(factor, factor, e.getX(), e.getY());
                    clampTranslation();
                    setImageMatrix(matrix);
                }
                return true;
            }
        });
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        post(this::fitToView);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) fitToView();
    }

    public void fitToView() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;
        int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;

        matrix.reset();
        baseScale = Math.min((float) vw / dw, (float) vh / dh);
        currentZoom = 1f;
        float dx = (vw - dw * baseScale) * 0.5f;
        float dy = (vh - dh * baseScale) * 0.5f;
        matrix.postScale(baseScale, baseScale);
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }

    private void clampTranslation() {
        Drawable d = getDrawable();
        if (d == null) return;
        int vw = getWidth(), vh = getHeight();
        float contentW = d.getIntrinsicWidth() * baseScale * currentZoom;
        float contentH = d.getIntrinsicHeight() * baseScale * currentZoom;

        matrix.getValues(values);
        float tx = values[Matrix.MTRANS_X];
        float ty = values[Matrix.MTRANS_Y];
        float dx = 0f, dy = 0f;

        if (contentW <= vw) {
            dx = (vw - contentW) * 0.5f - tx;
        } else {
            if (tx > 0f) dx = -tx;
            else if (tx + contentW < vw) dx = vw - (tx + contentW);
        }
        if (contentH <= vh) {
            dy = (vh - contentH) * 0.5f - ty;
        } else {
            if (ty > 0f) dy = -ty;
            else if (ty + contentH < vh) dy = vh - (ty + contentH);
        }
        if (dx != 0f || dy != 0f) matrix.postTranslate(dx, dy);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            lastX = event.getX();
            lastY = event.getY();
            dragging = true;
        } else if (action == MotionEvent.ACTION_MOVE && dragging && !scaleDetector.isInProgress() && currentZoom > 1.02f) {
            float dx = event.getX() - lastX;
            float dy = event.getY() - lastY;
            lastX = event.getX();
            lastY = event.getY();
            matrix.postTranslate(dx, dy);
            clampTranslation();
            setImageMatrix(matrix);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false;
        }
        return true;
    }
}
