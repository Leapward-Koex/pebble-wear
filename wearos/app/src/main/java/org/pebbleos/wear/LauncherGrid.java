package org.pebbleos.wear;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.List;
import org.pebbleos.wear.WearAppsActivity.App;

final class LauncherGrid extends BaseAdapter implements AbsListView.OnScrollListener {
    private final WearAppsActivity activity;
    private final GridGeometry geometry;
    private final ListView list;
    private final List<List<App>> rows = new ArrayList<>();
    private int featuredRows;
    private boolean recents;
    private boolean populated;

    LauncherGrid(WearAppsActivity activity, ListView list) {
        this.activity = activity;
        this.list = list;
        var metrics = activity.getResources().getDisplayMetrics();
        geometry = new GridGeometry(Math.min(metrics.widthPixels, metrics.heightPixels));
        list.setDivider(null);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setVerticalScrollBarEnabled(false);
        list.setItemsCanFocus(true);
        list.setPadding(0, 0, 0, geometry.step);
        list.setOnScrollListener(this);
        list.setRecyclerListener(view -> {
            if (view instanceof GridRow row) {
                row.unbind();
            }
        });
    }

    void submit(List<App> featured, List<App> catalogue, boolean hasRecents) {
        int first = list.getFirstVisiblePosition();
        int origin = list.getChildCount() > 0 ? list.getChildAt(0).getTop() : 0;
        int previousRows = featuredRows;
        populated = true;
        recents = hasRecents;
        rows.clear();
        addRows(featured);
        featuredRows = rows.size();
        var all = new ArrayList<App>();
        if (recents) {
            all.add(WearAppsActivity.QUICK_CONTROLS);
        }
        all.addAll(catalogue);
        addRows(all);
        notifyDataSetChanged();
        if (first > previousRows && previousRows != featuredRows) {
            list.setSelectionFromTop(first + featuredRows - previousRows, origin);
        }
    }

    private void addRows(List<App> apps) {
        for (int start = 0; start < apps.size(); start += GridGeometry.COLUMNS) {
            rows.add(apps.subList(start, Math.min(start + GridGeometry.COLUMNS, apps.size())));
        }
    }

    @Override public int getCount() {
        return populated ? rows.size() + 1 : 0;
    }

    @Override public List<App> getItem(int position) {
        return position == 0 ? List.of() : rows.get(position - 1);
    }

    @Override public long getItemId(int position) {
        return position;
    }

    @Override public int getViewTypeCount() {
        return 2;
    }

    @Override public int getItemViewType(int position) {
        return position == 0 ? 0 : 1;
    }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        if (position == 0) {
            return shortcut();
        }
        var row = recycled instanceof GridRow previous ? previous : new GridRow();
        row.bind(position, getItem(position));
        return row;
    }

    private FrameLayout shortcut() {
        var row = new FrameLayout(activity);
        row.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, geometry.header));
        var button = new ImageView(activity);
        button.setImageResource(recents ? R.drawable.ic_grid_recents : R.drawable.ic_grid_controls);
        button.setContentDescription(recents ? "Recent apps" : "Quick controls");
        button.setDuplicateParentStateEnabled(true);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset = geometry.icon / 9;
        button.setPadding(inset, inset, inset, inset);
        var shape = new GradientDrawable();
        shape.setColor(recents ? 0xff303236 : 0xff20362f);
        shape.setCornerRadius(geometry.header);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff), shape, null));
        row.addView(button, new FrameLayout.LayoutParams(geometry.step, geometry.header * 7 / 10, Gravity.CENTER));
        row.setContentDescription(button.getContentDescription());
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setFocusable(true);
        row.setOnClickListener(view -> {
            if (recents) {
                activity.openRecents();
            } else {
                activity.showControls();
            }
        });
        if (recents) {
            row.setOnLongClickListener(view -> {
                activity.showControls();
                return true;
            });
        }
        return row;
    }

    @Override public void onScrollStateChanged(AbsListView view, int state) {}

    @Override public void onScroll(AbsListView view, int first, int visible, int total) {
        for (int index = 0; index < view.getChildCount(); index++) {
            if (view.getChildAt(index) instanceof GridRow row) {
                row.adjustForEdge(view.getHeight());
            }
        }
    }

    private final class GridRow extends LinearLayout {
        private final Paint surface = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean firstFeatured;
        private boolean lastFeatured;
        private boolean featured;

        GridRow() {
            super(activity);
            setGravity(Gravity.CENTER);
            setOrientation(HORIZONTAL);
            setWillNotDraw(false);
            surface.setColor(0xff18191d);
            for (int column = 0; column < GridGeometry.COLUMNS; column++) {
                addView(new Cell(), new LayoutParams(geometry.step, geometry.step));
            }
        }

        void bind(int position, List<App> entries) {
            featured = position <= featuredRows;
            firstFeatured = position == 1;
            lastFeatured = position == featuredRows;
            int top = position == featuredRows + 1 && featuredRows > 0 ? geometry.gap : 0;
            setPadding(0, top, 0, 0);
            for (int column = 0; column < getChildCount(); column++) {
                Cell cell = (Cell) getChildAt(column);
                if (column < entries.size()) {
                    cell.setVisibility(VISIBLE);
                    cell.bind(entries.get(column), featured);
                } else {
                    cell.unbind();
                    cell.setVisibility(GONE);
                }
            }
            invalidate();
        }

        void unbind() {
            for (int index = 0; index < getChildCount(); index++) {
                ((Cell) getChildAt(index)).unbind();
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            if (featured) {
                float inset = (getWidth() - geometry.step * GridGeometry.COLUMNS) / 2f - geometry.gap / 2f;
                float radius = geometry.step * 0.52f;
                canvas.drawRoundRect(inset, firstFeatured ? 0 : -radius, getWidth() - inset,
                        lastFeatured ? getHeight() : getHeight() + radius, radius, radius, surface);
            }
        }

        void adjustForEdge(int height) {
            float center = getTop() + getPaddingTop() + geometry.step / 2f;
            int columns = 0;
            while (columns < getChildCount() && getChildAt(columns).getVisibility() == VISIBLE) {
                columns++;
            }
            for (int index = 0; index < columns; index++) {
                View cell = getChildAt(index);
                float column = index - (columns - 1) / 2f;
                float scale = geometry.scale(center, height, column);
                cell.setScaleX(scale);
                cell.setScaleY(scale);
                cell.setTranslationX(geometry.offset(scale, column));
            }
        }
    }

    private final class Cell extends FrameLayout {
        private final LauncherIcon icon;
        private final ImageView badge;
        private App bound;

        Cell() {
            super(activity);
            icon = new LauncherIcon(activity);
            var circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(0xff222329);
            icon.setBackground(circle);
            icon.setClipToOutline(true);
            addView(icon, new LayoutParams(geometry.icon, geometry.icon, Gravity.CENTER));
            badge = new ImageView(activity);
            badge.setImageResource(R.drawable.ic_grid_pin);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size = Math.round(geometry.icon * 0.36f);
            var placement = new LayoutParams(size, size, Gravity.BOTTOM | Gravity.END);
            placement.bottomMargin = (geometry.step - geometry.icon) / 2;
            placement.setMarginEnd(placement.bottomMargin);
            addView(badge, placement);
            setFocusable(true);
            setOnClickListener(view -> {
                if (bound != null) {
                    activity.openApp(bound);
                }
            });
        }

        void bind(App app, boolean featured) {
            bound = app;
            boolean controls = app == WearAppsActivity.QUICK_CONTROLS;
            boolean pinned = !controls && activity.pinned(app);
            badge.setVisibility(pinned ? VISIBLE : GONE);
            setContentDescription(app.label());
            setStateDescription(pinned ? "Pinned" : featured ? "Frequently used" : null);
            setOnLongClickListener(controls ? null : view -> {
                activity.togglePin(app);
                return true;
            });
            setLongClickable(!controls);
            int inset = controls ? geometry.icon / 5 : 0;
            icon.setPadding(inset, inset, inset, inset);
            ((GradientDrawable) icon.getBackground()).setColor(controls ? 0xff20362f : 0xff222329);
            activity.loadIcon(icon, app, geometry.icon);
        }

        void unbind() {
            bound = null;
            icon.unbind();
        }

        @Override public void setPressed(boolean pressed) {
            boolean changed = isPressed() != pressed;
            super.setPressed(pressed);
            if (changed && icon != null) {
                float scale = pressed ? 0.86f : 1f;
                icon.animate().scaleX(scale).scaleY(scale).setDuration(85).start();
            }
        }
    }
}
