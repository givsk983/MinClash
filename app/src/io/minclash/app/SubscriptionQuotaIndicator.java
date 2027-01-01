package io.minclash.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;

import static io.minclash.app.AppUi.*;

/** A compact, stationary entry point; the arc always represents remaining quota. */
final class SubscriptionQuotaIndicator extends View {
    private static final Typeface BOLD_TYPEFACE = Typeface.create("sans-serif-medium", Typeface.BOLD);
    private static final Typeface NORMAL_TYPEFACE = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final RectF badgeRect = new RectF();
    private final float density, scaledDensity, hairline;
    private double ratio = -1;
    private float displayedRatio = -1f;
    private ValueAnimator arcAnimator;
    private String percent = "—", expiry = "日期未知";
    private int quotaColor = MINT, expiryColor = MUTED;
    private boolean expiryWarning;

    SubscriptionQuotaIndicator(Context context, Runnable open) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        hairline = Math.max(1f, Math.round(0.65f * density));
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setOnClickListener(view -> open.run());
    }

    void bind(SubscriptionCatalog.Entry entry, SubscriptionUsage usage, long now) {
        double nextRatio = usage.remainingRatio();
        boolean ratioChanged = Math.abs(nextRatio - ratio) > 0.0005;
        ratio = nextRatio;
        percent = ratio < 0 ? "—" : ratio > 0 && ratio < .01 ? "<1%" : (int) Math.floor(ratio * 100) + "%";
        quotaColor = ratio >= 0 && ratio <= .05 ? RED : ratio >= 0 && ratio <= .2 ? AMBER : MINT;
        long left = usage.expire() < 0 ? Long.MAX_VALUE : usage.expire() * 1000 - now;
        expiry = usage.expire() < 0 ? "未知" : left <= 0 ? "已到期" : left < 3_600_000 ? "<1小时"
            : left < SubscriptionReminderPolicy.DAY ? ((left + 3_599_999) / 3_600_000) + "小时"
            : ((left + SubscriptionReminderPolicy.DAY - 1) / SubscriptionReminderPolicy.DAY) + "天";
        expiryWarning = left <= 7 * SubscriptionReminderPolicy.DAY;
        expiryColor = left <= SubscriptionReminderPolicy.DAY ? RED : expiryWarning ? AMBER : MUTED;
        String description = "订阅额度，" + entry.name() + "，剩余 " + SubscriptionUsage.bytes(usage.remaining())
            + (ratio < 0 ? "" : "，" + percent) + "，" + usage.expiryLabel(now) + "，点按查看流量、有效期和提醒设置";
        setContentDescription(description);
        setTooltipText(description);

        if (ratioChanged) animateArcTo((float) ratio);
        invalidate();
    }

    private void animateArcTo(float target) {
        if (arcAnimator != null) {
            arcAnimator.cancel();
            arcAnimator = null;
        }
        if (target < 0f) {
            displayedRatio = -1f;
            return;
        }
        float start = displayedRatio < 0f ? 0f : displayedRatio;
        if (!isAttachedToWindow() || Math.abs(target - start) < 0.001f) {
            displayedRatio = target;
            return;
        }
        arcAnimator = ValueAnimator.ofFloat(start, target);
        arcAnimator.setDuration(340);
        arcAnimator.setInterpolator(new DecelerateInterpolator());
        arcAnimator.addUpdateListener(a -> {
            displayedRatio = (float) a.getAnimatedValue();
            invalidate();
        });
        arcAnimator.start();
    }

    /** Two gentle pulses that point first-time users at the ring; skipped when animations are off. */
    void pulse() {
        if (!ValueAnimator.areAnimatorsEnabled() || getWidth() == 0) return;
        animate().cancel();
        setScaleX(1f);
        setScaleY(1f);
        setPivotX(getWidth() / 2f);
        setPivotY(23f * density);
        pulse(2);
    }

    private void pulse(int remaining) {
        if (remaining <= 0) return;
        animate().scaleX(1.14f).scaleY(1.14f).setDuration(200).setInterpolator(new DecelerateInterpolator())
            .withEndAction(() -> animate().scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(() -> pulse(remaining - 1)).start())
            .start();
    }

    @Override protected void onDetachedFromWindow() {
        if (arcAnimator != null) {
            arcAnimator.cancel();
            arcAnimator = null;
        }
        animate().cancel();
        setScaleX(1f);
        setScaleY(1f);
        super.onDetachedFromWindow();
    }

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float x = getWidth() / 2f;
        float y = 23f * density;
        float outerRadius = 21.5f * density;
        float ringRadius = 17.5f * density;
        int discStroke = tone(0x1AFFFFFF, 0x160F172A);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(CARD);
        canvas.drawCircle(x, y, outerRadius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(hairline);
        paint.setColor(discStroke);
        canvas.drawCircle(x, y, outerRadius - hairline / 2f, paint);

        paint.setStrokeWidth(3.2f * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(ratio >= 0
            ? (quotaColor & 0x00FFFFFF) | (isLightMode() ? 0x22000000 : 0x28000000)
            : BORDER);
        canvas.drawCircle(x, y, ringRadius, paint);

        if (displayedRatio > 0f) {
            arc.set(x - ringRadius, y - ringRadius, x + ringRadius, y + ringRadius);
            paint.setColor(quotaColor);
            canvas.drawArc(arc, -90f, 360f * displayedRatio, false, paint);
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(TEXT);
        paint.setTypeface(BOLD_TYPEFACE);
        paint.setFontFeatureSettings("tnum");
        text(canvas, percent, x, y, 11f * scaledDensity, 27f * density);

        float badgeTop = 47.5f * density;
        float badgeBottom = 63f * density;
        float badgeRadius = 8f * density;
        badgeRect.set(2f * density, badgeTop, getWidth() - 2f * density, badgeBottom);

        paint.setTypeface(NORMAL_TYPEFACE);
        paint.setColor(expiryWarning ? (expiryColor == RED ? RED_SOFT : AMBER_SOFT) : CARD);
        canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(hairline);
        paint.setColor(expiryWarning ? ((expiryColor & 0x00FFFFFF) | 0x44000000) : discStroke);
        badgeRect.inset(hairline / 2f, hairline / 2f);
        canvas.drawRoundRect(badgeRect, badgeRadius - hairline / 2f, badgeRadius - hairline / 2f, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(expiryColor);
        text(canvas, expiry, x, (badgeTop + badgeBottom) / 2f, 9.8f * scaledDensity, getWidth() - 8f * density);

        if (expiryWarning) {
            float dotX = x + 13.5f * density;
            float dotY = y - 13.5f * density;
            paint.setColor(BG);
            canvas.drawCircle(dotX, dotY, 5.2f * density, paint);
            paint.setColor(expiryColor);
            canvas.drawCircle(dotX, dotY, 3.4f * density, paint);
        }
        if (isPressed() || isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * density);
            paint.setColor(MINT);
            canvas.drawCircle(x, y, outerRadius - 0.75f * density, paint);
        }
    }

    private void text(Canvas canvas, String value, float x, float centerY, float size, float width) {
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(size);
        float measured = paint.measureText(value);
        if (measured > width) paint.setTextSize(size * width / measured);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        canvas.drawText(value, x, centerY - (metrics.ascent + metrics.descent) / 2f, paint);
    }
}
