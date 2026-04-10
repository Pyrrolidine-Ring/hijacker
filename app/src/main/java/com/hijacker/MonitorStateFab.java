package com.hijacker;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.drawable.DrawableCompat;

/**
 * Circular control: thick outer ring = desired monitor on/off (green/red), inner core = detected
 * state from {@link MonitorMode#probeInMonitorMode()} (green/red/gray unknown). Wi‑Fi glyph is semi‑transparent.
 * <p>While desired and known detected state disagree, a spinner is drawn between core and ring and the control
 * does not accept clicks (spam‑proof during host transitions).
 */
public class MonitorStateFab extends View{

    private static final int COLOR_ON = 0xFF43A047;
    private static final int COLOR_OFF = 0xFFC62828;
    private static final int COLOR_UNKNOWN = 0xFF757575;

    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spinnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF spinnerOval = new RectF();
    private Drawable wifiDrawable;
    private boolean desiredOn;
    private Boolean detectedOn;

    private float borderWidthPx;
    private float spinnerStrokePx;
    private ValueAnimator spinnerAnimator;
    private float spinnerRotationDeg;

    public MonitorStateFab(Context ctx){
        super(ctx);
        init(ctx);
    }

    public MonitorStateFab(Context ctx, AttributeSet attrs){
        super(ctx, attrs);
        init(ctx);
    }

    public MonitorStateFab(Context ctx, AttributeSet attrs, int defStyleAttr){
        super(ctx, attrs, defStyleAttr);
        init(ctx);
    }

    private void init(Context ctx){
        borderWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6f, ctx.getResources().getDisplayMetrics());
        spinnerStrokePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2.5f, ctx.getResources().getDisplayMetrics());
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeCap(Paint.Cap.ROUND);
        spinnerPaint.setStyle(Paint.Style.STROKE);
        spinnerPaint.setStrokeCap(Paint.Cap.ROUND);
        spinnerPaint.setColor(0xE6FFFFFF);
        wifiDrawable = AppCompatResources.getDrawable(ctx, R.drawable.ic_monitor_fab_wifi);
        if(wifiDrawable != null){
            wifiDrawable = wifiDrawable.mutate();
            DrawableCompat.setTint(wifiDrawable, 0xFFFFFFFF);
        }
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        updateAwaitingUi();
    }

    /** Known detected state disagrees with desired; unknown ({@code null}) does not block. */
    private boolean isAwaitingSync(){
        if(detectedOn == null) return false;
        return desiredOn != detectedOn;
    }

    private void updateAwaitingUi(){
        boolean awaiting = isAwaitingSync();
        setClickable(!awaiting);
        setFocusable(!awaiting);
        if(awaiting){
            if(isAttachedToWindow()) startSpinnerAnimation();
        }else{
            stopSpinnerAnimation();
        }
        invalidate();
    }

    private void startSpinnerAnimation(){
        if(spinnerAnimator != null && spinnerAnimator.isRunning()) return;
        spinnerAnimator = ValueAnimator.ofFloat(0f, 360f);
        spinnerAnimator.setDuration(900);
        spinnerAnimator.setRepeatCount(ValueAnimator.INFINITE);
        spinnerAnimator.setInterpolator(new LinearInterpolator());
        spinnerAnimator.addUpdateListener(a -> {
            spinnerRotationDeg = (float)a.getAnimatedValue();
            postInvalidateOnAnimation();
        });
        spinnerAnimator.start();
    }

    private void stopSpinnerAnimation(){
        if(spinnerAnimator != null){
            spinnerAnimator.cancel();
            spinnerAnimator = null;
        }
        spinnerRotationDeg = 0f;
    }

    @Override
    protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(isAwaitingSync()) startSpinnerAnimation();
    }

    @Override
    protected void onDetachedFromWindow(){
        stopSpinnerAnimation();
        super.onDetachedFromWindow();
    }

    public void setDesiredOn(boolean on){
        desiredOn = on;
        borderPaint.setColor(on ? COLOR_ON : COLOR_OFF);
        updateAwaitingUi();
    }

    /** {@code null} = probe unknown / no check configured. */
    public void setDetected(Boolean on){
        detectedOn = on;
        if(on == null){
            corePaint.setColor(COLOR_UNKNOWN);
        }else{
            corePaint.setColor(on ? COLOR_ON : COLOR_OFF);
        }
        updateAwaitingUi();
    }

    public boolean isDesiredOn(){
        return desiredOn;
    }

    @Override
    protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float pad = borderWidthPx * 0.5f;
        float outerR = Math.min(cx, cy) - pad;
        float coreR = Math.max(outerR - borderWidthPx, outerR * 0.35f);

        corePaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, coreR, corePaint);

        if(isAwaitingSync()){
            float innerBorderEdge = outerR - borderWidthPx;
            float midR = (coreR + innerBorderEdge) * 0.5f;
            spinnerOval.set(cx - midR, cy - midR, cx + midR, cy + midR);
            spinnerPaint.setStrokeWidth(spinnerStrokePx);
            canvas.save();
            canvas.rotate(spinnerRotationDeg, cx, cy);
            canvas.drawArc(spinnerOval, -90f, 95f, false, spinnerPaint);
            canvas.restore();
        }

        borderPaint.setStrokeWidth(borderWidthPx);
        canvas.drawCircle(cx, cy, outerR - borderWidthPx * 0.5f, borderPaint);

        if(wifiDrawable != null){
            int side = Math.round(coreR * 1.45f);
            int left = Math.round(cx - side * 0.5f);
            int top = Math.round(cy - side * 0.5f);
            wifiDrawable.setBounds(left, top, left + side, top + side);
            wifiDrawable.setAlpha(130);
            wifiDrawable.draw(canvas);
        }
    }
}
