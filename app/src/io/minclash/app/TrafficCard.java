package io.minclash.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

final class TrafficCard extends LinearLayout {
    private final TextView upload;
    private final TextView download;
    private final TrafficMonitor.Observer observer = this::bind;

    TrafficCard(Context context) {
        super(context);
        AppUi ui = new AppUi(context);
        setOrientation(VERTICAL);
        setFocusable(true);
        setScreenReaderFocusable(true);
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16));
        setBackground(new RippleDrawable(ColorStateList.valueOf(AppUi.RIPPLE), ui.overviewCardSurface(), null));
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
        download = addRateTile(ui, rates, "下载", R.drawable.ic_arrow_down, AppUi.MINT, false);
        upload = addRateTile(ui, rates, "上传", R.drawable.ic_arrow_up, AppUi.AMBER, true);
        ui.add(this, rates, 12);
    }

    private TextView addRateTile(AppUi ui, LinearLayout rates, String title, int iconRes, int tint, boolean marginStart) {
        LinearLayout tile = ui.column();
        tile.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        tile.setBackground(ui.surface(AppUi.SURFACE_ALT, 14));

        LinearLayout labelRow = ui.row();
        labelRow.addView(ui.icon(iconRes, 13, tint));
        TextView label = ui.label(title, 12, AppUi.MUTED, false);
        LayoutParams labelParams = new LayoutParams(-2, -2);
        labelParams.setMarginStart(ui.dp(5));
        labelRow.addView(label, labelParams);
        ui.add(tile, labelRow, 0);

        TextView value = ui.label("—", 22, AppUi.TEXT, true);
        ui.tnum(value);
        ui.add(tile, value, 6);

        LayoutParams params = new LayoutParams(0, -2, 1);
        if (marginStart) params.setMarginStart(ui.dp(10));
        rates.addView(tile, params);
        return value;
    }

    void setActive(boolean active) {
        if (active) TrafficMonitor.INSTANCE.observe(getContext(), observer, false);
        else TrafficMonitor.INSTANCE.stopObserving(observer);
    }

    private void bind(TrafficMonitor.Reading reading, TrafficMonitor.Rate rate) {
        setRate(download, rate == null ? -1 : rate.download());
        setRate(upload, rate == null ? -1 : rate.upload());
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
}
