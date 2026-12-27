package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/** Real-time download/upload traffic card with subtle embedded sparkline waveforms. */
final class TrafficCard extends LinearLayout {
    private final TextView upload;
    private final TextView download;
    private final SparklineView downloadSpark;
    private final SparklineView uploadSpark;
    private final TrafficMonitor.Observer observer = this::bind;

    TrafficCard(Context context) {
        super(context);
        AppUi ui = new AppUi(context);
        setOrientation(VERTICAL);
        setFocusable(true);
        setScreenReaderFocusable(true);
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16));
        setBackground(ui.overviewCardSurface());
        setClipToOutline(true);
        setForeground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), null, ui.surface(Color.WHITE, 22)));
        ui.styleCardElevation(this);

        LinearLayout heading = ui.row();
        heading.addView(ui.iconBadge(R.drawable.ic_traffic, AppUi.MINT, AppUi.ACCENT_SOFT, 30, 16));
        TextView title = ui.label("实时流量", 15, AppUi.TEXT, true);
        title.setAccessibilityHeading(true);
        LayoutParams titleParams = new LayoutParams(0, -2, 1);
        titleParams.setMarginStart(ui.dp(10));
        heading.addView(title, titleParams);

        LinearLayout detailCue = ui.row();
        detailCue.addView(ui.label("详情", 12, AppUi.MUTED, false));
        LayoutParams chevParams = new LayoutParams(ui.dp(14), ui.dp(14));
        chevParams.setMarginStart(ui.dp(2));
        detailCue.addView(ui.icon(R.drawable.ic_chevron_right, 14, AppUi.MUTED), chevParams);
        heading.addView(detailCue);
        ui.add(this, heading, 0);

        LinearLayout rates = new LinearLayout(context);
        rates.setOrientation(HORIZONTAL);
        rates.setBaselineAligned(false);
        downloadSpark = new SparklineView(context, ui, AppUi.MINT, false);
        download = addRateTile(ui, rates, "下载", R.drawable.ic_arrow_down, AppUi.MINT, downloadSpark, false);
        uploadSpark = new SparklineView(context, ui, AppUi.AMBER, true);
        upload = addRateTile(ui, rates, "上传", R.drawable.ic_arrow_up, AppUi.AMBER, uploadSpark, true);
        ui.add(this, rates, 12);
    }

    private TextView addRateTile(AppUi ui, LinearLayout rates, String title, int iconRes, int tint,
                                 SparklineView sparkline, boolean marginStart) {
        FrameLayout tile = new FrameLayout(getContext());
        tile.setBackground(ui.tileSurface(14));
        tile.setClipToOutline(true);
        tile.setMinimumHeight(ui.dp(78));

        FrameLayout.LayoutParams sparkParams = new FrameLayout.LayoutParams(-1, ui.dp(34), Gravity.BOTTOM);
        tile.addView(sparkline, sparkParams);

        LinearLayout content = ui.column();
        content.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));

        LinearLayout labelRow = ui.row();
        FrameLayout microBadge = new FrameLayout(getContext());
        int microBg = (tint & 0x00FFFFFF) | (AppUi.isLightMode() ? 0x18000000 : 0x22000000);
        microBadge.setBackground(ui.surface(microBg, 100));
        microBadge.addView(ui.icon(iconRes, 11, tint), new FrameLayout.LayoutParams(ui.dp(11), ui.dp(11), Gravity.CENTER));
        labelRow.addView(microBadge, new LayoutParams(ui.dp(18), ui.dp(18)));

        TextView label = ui.label(title, 12, AppUi.MUTED, false);
        LayoutParams labelParams = new LayoutParams(-2, -2);
        labelParams.setMarginStart(ui.dp(6));
        labelRow.addView(label, labelParams);
        ui.add(content, labelRow, 0);

        TextView value = ui.label("—", 20, AppUi.TEXT, true);
        value.setGravity(Gravity.CENTER_VERTICAL);
        value.setMaxLines(1);
        value.setEllipsize(TextUtils.TruncateAt.END);
        ui.tnum(value);
        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(-1, ui.dp(28));
        valueParams.topMargin = ui.dp(8);
        content.addView(value, valueParams);

        tile.addView(content, new FrameLayout.LayoutParams(-1, -1));

        LayoutParams params = new LayoutParams(0, ui.dp(78), 1);
        if (marginStart) params.setMarginStart(ui.dp(10));
        rates.addView(tile, params);
        return value;
    }

    void setActive(boolean active) {
        if (active) TrafficMonitor.INSTANCE.observe(getContext(), observer, false);
        else TrafficMonitor.INSTANCE.stopObserving(observer);
    }

    private void bind(TrafficMonitor.Reading reading, TrafficMonitor.Rate rate) {
        if (rate == null) {
            setRate(download, -1);
            setRate(upload, -1);
            downloadSpark.clear();
            uploadSpark.clear();
            return;
        }
        setRate(download, rate.download());
        setRate(upload, rate.upload());
        List<TrafficMonitor.Rate> history = TrafficMonitor.INSTANCE.history();
        downloadSpark.update(history);
        uploadSpark.update(history);
    }

    private void setRate(TextView target, long rate) {
        String formatted = TrafficMonitor.formatRate(rate);
        if (formatted.contentEquals(target.getText())) return;
        SpannableString text = new SpannableString(formatted);
        int unit = formatted.indexOf(' ') + 1;
        if (unit > 0) {
            text.setSpan(new RelativeSizeSpan(.56f), unit, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new ForegroundColorSpan(AppUi.MUTED), unit, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        target.setText(text);
    }

    private static final class SparklineView extends View {
        private static final int MAX_POINTS = 24;
        private final long[] samples = new long[MAX_POINTS];
        private final float[] xs = new float[MAX_POINTS];
        private final float[] ys = new float[MAX_POINTS];
        private int count;
        private long maxValue;
        private final boolean isUpload;
        private final int rgb;
        private final float density;
        private final Path linePath = new Path();
        private final Path fillPath = new Path();
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SparklineView(Context context, AppUi ui, int tint, boolean isUpload) {
            super(context);
            this.isUpload = isUpload;
            this.rgb = tint & 0x00FFFFFF;
            this.density = ui.dpf(1f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(1.5f * density);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            linePaint.setColor(rgb | 0x90000000);

            fillPaint.setStyle(Paint.Style.FILL);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(rgb | 0xCC000000);
        }

        void clear() {
            if (count == 0) return;
            count = 0;
            maxValue = 0;
            invalidate();
        }

        void update(List<TrafficMonitor.Rate> history) {
            int n = 0;
            long max = 0;
            if (history != null) {
                int size = history.size();
                int start = Math.max(0, size - MAX_POINTS);
                for (int i = start; i < size; i++) {
                    TrafficMonitor.Rate sample = history.get(i);
                    long value = isUpload ? sample.upload() : sample.download();
                    if (value < 0) continue;
                    samples[n++] = value;
                    if (value > max) max = value;
                }
            }
            count = n;
            maxValue = max;
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (h > 0) {
                fillPaint.setShader(new LinearGradient(0f, 0f, 0f, h,
                    rgb | 0x2E000000, rgb, Shader.TileMode.CLAMP));
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (count < 2 || maxValue <= 0) return;
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float topPad = 4f * density;
            float bottomPad = 2f * density;
            float drawH = Math.max(1f, h - topPad - bottomPad);
            float rightEdge = w - 3f * density;
            float step = rightEdge / (count - 1);

            for (int i = 0; i < count; i++) {
                xs[i] = i * step;
                float norm = (float) samples[i] / (float) maxValue;
                ys[i] = topPad + drawH * (1f - norm);
            }

            linePath.reset();
            linePath.moveTo(xs[0], ys[0]);
            for (int i = 1; i < count; i++) {
                float midX = (xs[i - 1] + xs[i]) / 2f;
                linePath.cubicTo(midX, ys[i - 1], midX, ys[i], xs[i], ys[i]);
            }

            fillPath.set(linePath);
            fillPath.lineTo(xs[count - 1], h);
            fillPath.lineTo(xs[0], h);
            fillPath.close();

            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);

            if (samples[count - 1] > 0) {
                canvas.drawCircle(xs[count - 1], ys[count - 1], 2.2f * density, dotPaint);
            }
        }
    }
}
