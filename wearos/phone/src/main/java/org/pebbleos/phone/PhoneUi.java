package org.pebbleos.phone;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import org.pebbleos.bridge.ui.Ui;

final class PhoneUi {
    static final int PAPER = R.color.pebble_paper;
    static final int INK = R.color.pebble_ink;
    static final int MUTED = R.color.pebble_muted;
    static final int LINE = R.color.pebble_line;
    static final int SURFACE = R.color.pebble_surface;
    static final int FOREST = R.color.pebble_forest;
    static final int ON_PRIMARY = R.color.pebble_on_primary;
    static final int MINT = R.color.pebble_mint;
    static final int LIME = R.color.pebble_lime;
    static final int HERO = R.color.pebble_hero;
    static final int HERO_DETAIL = R.color.pebble_hero_detail;
    static final int HERO_INK = R.color.pebble_hero_ink;
    static final int ON_LIME = R.color.pebble_on_lime;


    private PhoneUi() {}

    static TextView text(Context context, String value, int size, int color) {
        TextView view = Ui.text(context, value, size, context.getColor(color));
        view.setIncludeFontPadding(true);
        view.setLineSpacing(dp(context, 2), 1f);
        view.setFallbackLineSpacing(true);
        return view;
    }

    static TextView title(Context context, String value, int size, int color) {
        TextView view = text(context, value, size, color);
        view.setTypeface(Typeface.create(size >= 28 ? "sans-serif" : "sans-serif-medium", size >= 28 ? Typeface.BOLD : Typeface.NORMAL));
        view.setLetterSpacing(size >= 24 ? -.03f : -.008f);
        return view;
    }

    static int dp(Context context, int size) { return Ui.dp(context, size); }

    static GradientDrawable surface(Context context, int fill, int radius, int border) {
        GradientDrawable drawable = Ui.shape(context.getColor(fill), radius, context);
        if (border != 0) drawable.setStroke(dp(context, 1), context.getColor(border));
        return drawable;
    }

    static RippleDrawable tap(Context context, int fill, int radius, int border) {
        return new RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.pebble_ripple)), surface(context, fill, radius, border), null);
    }

    static void add(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.bottomMargin = dp(parent.getContext(), margin);
        parent.addView(view, layout);
    }

    static LinearLayout panel(Context context, int fill, int radius, int padding) {
        LinearLayout panel = Ui.column(context);
        int inset = dp(context, padding);
        panel.setPadding(inset, inset, inset, inset);
        panel.setBackground(surface(context, fill, radius, 0));
        return panel;
    }

    static Button button(Context context, String label, int fill, int ink, int border, Runnable action) {
        Button button = new Button(context);
        button.setText(label);
        button.setTag("button:" + label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(context.getColor(ink));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0);
        button.setStateListAnimator(null);
        button.setBackground(tap(context, fill, 15, border));
        button.setMinimumHeight(dp(context, 52));
        button.setPadding(dp(context, 16), dp(context, 11), dp(context, 16), dp(context, 11));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static ImageView icon(Context context, int resource, int tint) {
        ImageView view = new ImageView(context);
        view.setImageResource(resource);
        view.setImageTintList(ColorStateList.valueOf(context.getColor(tint)));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    static LinearLayout row(Context context, String name, String detail, Runnable action) {
        return item(context, 0, name, detail, action);
    }

    static final class Item extends LinearLayout {
        final TextView heading;
        final TextView subtitle;

        Item(Context context) {
            super(context);
            heading = title(context, "", 16, INK);
            subtitle = text(context, "", 14, MUTED);
        }
    }

    static Item item(Context context, int glyph, String name, String detail, Runnable action) {
        Item row = new Item(context);
        row.heading.setText(name);
        row.subtitle.setText(detail);
        row.setTag("row:" + name);
        row.setMinimumHeight(dp(context, 56));
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(context, 16);
        row.setPaddingRelative(pad, dp(context, 13), pad, dp(context, 13));
        row.setBackground(action == null ? surface(context, SURFACE, 18, 0) : tap(context, SURFACE, 18, 0));
        if (glyph != 0) {
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(dp(context, 24), dp(context, 24));
            space.setMarginEnd(dp(context, 15));
            row.addView(icon(context, glyph, INK), space);
        }
        LinearLayout labels = Ui.column(context);
        labels.addView(row.heading);
        if (!detail.isEmpty()) labels.addView(row.subtitle);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
        if (action != null) {
            LinearLayout.LayoutParams arrow = new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18));
            arrow.setMarginStart(dp(context, 12));
            row.addView(icon(context, R.drawable.arrow_next, MUTED), arrow);
            row.setFocusable(true);
            row.setOnClickListener(v -> action.run());
        }
        return row;
    }

    static View toggle(Context context, String name, String detail, boolean checked, Runnable action) {
        LinearLayout row = row(context, name, detail, null);
        row.setBackground(tap(context, SURFACE, 18, 0));
        row.setOnClickListener(v -> action.run());
        row.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 30) row.setStateDescription(checked ? "On" : "Off");
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(checked);
            }
        });
        Switch indicator = new Switch(context);
        indicator.setChecked(checked);
        indicator.setClickable(false);
        indicator.setFocusable(false);
        indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
        space.setMarginStart(dp(context, 12));
        row.addView(indicator, space);
        return row;
    }

    static LinearLayout group(Context context) {
        LinearLayout group = panel(context, SURFACE, 18, 0);
        group.setClipToOutline(true);
        return group;
    }

    static void join(LinearLayout group, View view) {
        Context context = group.getContext();
        if (group.getChildCount() > 0) {
            LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(-1, 1);
            divider.setMarginStart(dp(context, 16));
            divider.setMarginEnd(dp(context, 16));
            View line = new View(context);
            line.setBackgroundColor(context.getColor(LINE));
            group.addView(line, divider);
        }
        view.setBackground(view.isClickable() ? tap(context, SURFACE, 0, 0) : null);
        add(group, view, 0);
    }

    static ImageView tool(Context context, int resource, String name, Runnable action) {
        ImageView icon = icon(context, resource, INK);
        int pad = dp(context, 12);
        icon.setPadding(pad, pad, pad, pad);
        icon.setBackground(tap(context, PAPER, 24, 0));
        icon.setContentDescription(name);
        icon.setTag("tool:" + name);
        icon.setTooltipText(name);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        icon.setFocusable(true);
        icon.setOnClickListener(v -> action.run());
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));
        return icon;
    }

    static LinearLayout toolbar(Context context, String label, Runnable back) {
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPaddingRelative(dp(context, 6), dp(context, 6), dp(context, 10), dp(context, 6));
        bar.addView(tool(context, R.drawable.arrow_back, "Back", back));
        TextView heading = title(context, label, 21, INK);
        heading.setAccessibilityHeading(true);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(0, -2, 1f);
        space.setMarginStart(dp(context, 6));
        bar.addView(heading, space);
        return bar;
    }

    static View tab(Context context, String label, int resource, boolean selected, Runnable action) {
        LinearLayout tab = Ui.column(context);
        tab.setGravity(Gravity.CENTER);
        tab.setMinimumHeight(dp(context, 62));
        tab.setPadding(0, dp(context, 4), 0, dp(context, 3));
        tab.setBackground(tap(context, SURFACE, 16, 0));
        tab.setContentDescription(label);
        tab.setSelected(selected);
        tab.setFocusable(true);
        tab.setOnClickListener(v -> action.run());
        ImageView glyph = icon(context, resource, selected ? FOREST : MUTED);
        glyph.setPadding(dp(context, 20), dp(context, 4), dp(context, 20), dp(context, 4));
        if (selected) glyph.setBackground(surface(context, MINT, 16, 0));
        tab.addView(glyph, new LinearLayout.LayoutParams(dp(context, 64), dp(context, 31)));
        TextView caption = title(context, label, 13, selected ? FOREST : MUTED);
        caption.setGravity(Gravity.CENTER);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tab.addView(caption, new LinearLayout.LayoutParams(-2, -2));
        return tab;
    }
}
