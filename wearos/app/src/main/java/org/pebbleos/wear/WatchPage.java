package org.pebbleos.wear;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.pebbleos.bridge.ui.Ui;

/** One scroll surface for Wear OS activities and full-screen prompts. */
final class WatchPage extends ScrollView {
    static final int SURFACE = 0xff192422;
    static final int AMBER = 0xffffcd88;
    private static final int ON_MINT = 0xff0b3525;
    private final LinearLayout content;
    private final Paint indicator = new Paint(Paint.ANTI_ALIAS_FLAG);

    WatchPage(Context context) {
        super(context);
        setBackgroundColor(Color.BLACK);
        setVerticalScrollBarEnabled(false);
        setFillViewport(true);
        setFocusableInTouchMode(true);
        content = Ui.column(context);
        content.setGravity(Gravity.CENTER);
        int inset = Math.max(dp(14), context.getResources().getDisplayMetrics().widthPixels / 13);
        boolean largeText = context.getResources().getConfiguration().fontScale > 1.1f;
        content.setPadding(inset, dp(largeText ? 31 : 25), inset, dp(22));
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        indicator.setStyle(Paint.Style.STROKE);
        indicator.setStrokeCap(Paint.Cap.ROUND);
        indicator.setStrokeWidth(dp(2));
    }

    /** Keep the current scroll position across a permission result or return from Settings. */
    void clear() {
        content.removeAllViews();
    }

    private int dp(int value) {
        return Ui.dp(getContext(), value);
    }

    private void append(View view, int gap) {
        var params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        if (content.getChildCount() > 0) params.topMargin = dp(gap);
        content.addView(view, params);
    }

    private TextView label(String text, int size, int color, boolean medium) {
        TextView view = medium ? Ui.title(getContext(), text, size) : Ui.text(getContext(), text, size, color);
        view.setTextColor(color);
        view.setFallbackLineSpacing(true);
        view.setLineSpacing(dp(1), 1);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    void title(String title) {
        title(0, title);
    }

    void title(int drawableId, String title) {
        var heading = new LinearLayout(getContext());
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(dp(14), 0, dp(14), dp(2));
        if (drawableId != 0) {
            var layout = new LinearLayout.LayoutParams(dp(21), dp(21));
            layout.setMarginEnd(dp(6));
            heading.addView(icon(drawableId, drawableId == R.drawable.watch_warning ? AMBER : Ui.ACCENT), layout);
        }
        var view = label(title, drawableId == 0 ? 19 : 17, Ui.TEXT, true);
        view.setAccessibilityHeading(true);
        heading.addView(view, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        append(heading, 5);
        setAccessibilityPaneTitle(title);
    }

    void section(String text) {
        var view = label(text, 13, Ui.ACCENT, true);
        view.setAccessibilityHeading(true);
        view.setPadding(0, 0, 0, dp(2));
        append(view, 13);
    }

    void message(String text) {
        note(text, Ui.MUTED);
    }

    void warning(String text) {
        note(text, AMBER);
    }

    private void note(String text, int color) {
        var view = label(text, 14, color, false);
        view.setPadding(dp(7), 0, dp(7), dp(1));
        append(view, 5);
    }

    private ImageView icon(int drawableId, int color) {
        var image = new ImageView(getContext());
        image.setImageResource(drawableId);
        image.setImageTintList(ColorStateList.valueOf(color));
        image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    void primary(String label, Runnable action) {
        action(label, true, action);
    }

    void button(String label, Runnable action) {
        action(label, false, action);
    }

    private Button makeButton(String label, boolean primary, Runnable action) {
        Button button = Ui.button(getContext(), label, primary, action);
        button.setTextColor(primary ? ON_MINT : Ui.TEXT);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), dp(9), dp(14), dp(9));
        button.setBackground(background(primary));
        return button;
    }

    void guideActions(Runnable more, Runnable done) {
        var actions = new LinearLayout(getContext());
        actions.setGravity(Gravity.CENTER);
        var help = makeButton("More", false, more);
        help.setContentDescription("More controls");
        var gotIt = makeButton("Got it", true, done);
        for (Button button : new Button[]{help, gotIt}) {
            button.setPadding(dp(9), dp(8), dp(9), dp(8));
            var params = new LinearLayout.LayoutParams(dp(66), LayoutParams.WRAP_CONTENT);
            params.leftMargin = params.rightMargin = dp(3);
            actions.addView(button, params);
        }
        append(actions, 6);
    }

    private void action(String label, boolean primary, Runnable action) {
        var button = makeButton(label, primary, action);
        var params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(5);
        params.leftMargin = params.rightMargin = dp(primary ? 7 : 16);
        content.addView(button, params);
    }

    private RippleDrawable background(boolean primary) {
        int ripple = primary ? 0x33000000 : 0x33ffffff;
        return new RippleDrawable(ColorStateList.valueOf(ripple),
                Ui.shape(primary ? Ui.ACCENT : SURFACE, primary ? 32 : 24, getContext()), null);
    }

    void tip(int drawableId, String title, String detail) {
        var line = row(drawableId, title, detail, null);
        // Instructions are lighter than tappable rows and have no button shape.
        line.setBackground(null);
        line.setMinimumHeight(0);
        line.setPaddingRelative(dp(9), dp(2), dp(6), dp(2));
    }

    View row(int drawableId, String title, String detail, Runnable action) {
        return row(drawableId, title, detail, Ui.MUTED, action);
    }

    View row(int drawableId, String title, String detail, int detailColor, Runnable action) {
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setPaddingRelative(dp(13), dp(8), dp(12), dp(8));
        row.setBackground(background(false));
        if (drawableId != 0) {
            var params = new LinearLayout.LayoutParams(dp(20), dp(20));
            params.setMarginEnd(dp(9));
            row.addView(icon(drawableId, Ui.ACCENT), params);
        }
        var labels = Ui.column(getContext());
        var name = label(title, 15, Ui.TEXT, true);
        name.setGravity(Gravity.START);
        labels.addView(name);
        if (detail != null && !detail.isEmpty()) {
            var summary = label(detail, 12, detailColor, false);
            summary.setGravity(Gravity.START);
            summary.setPadding(0, dp(2), 0, 0);
            labels.addView(summary);
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        row.setScreenReaderFocusable(true);
        if (action != null) {
            row.setFocusable(true);
            row.setOnClickListener(v -> action.run());
        }
        append(row, 5);
        return row;
    }

    Dialog dialog(Activity owner) {
        var dialog = new Dialog(owner, R.style.PebbleTheme);
        dialog.setContentView(this);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        return dialog;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestFocus();
        var controller = getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.systemBars());
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            scrollBy(0, Math.round(-delta * ViewConfiguration.get(getContext()).getScaledVerticalScrollFactor()));
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    // A straight scrollbar would disappear under the round bezel.
    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        int height = getHeight();
        int overflow = content.getHeight() - height;
        if (overflow <= 0) return;
        int offset = getScrollY();
        float start = Math.max(0f, Math.min(1f, (float) offset / overflow));
        float thumb = Math.max(6, 42f * height / content.getHeight());
        float inset = dp(3);
        float right = getWidth() - inset;
        float bottom = height - inset + offset;
        indicator.setColor(0xff37443f);
        canvas.drawArc(inset, offset + inset, right, bottom, -21, 42, false, indicator);
        indicator.setColor(Ui.ACCENT);
        canvas.drawArc(inset, offset + inset, right, bottom, -21 + start * (42 - thumb), thumb, false, indicator);
    }
}
