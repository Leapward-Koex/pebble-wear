package org.pebbleos.wear;

final class GridGeometry {
    static final int COLUMNS = 3;
    final int step;
    final int icon;
    final int header;
    final int gap;

    GridGeometry(int diameter) {
        step = Math.round(diameter * 0.26f);
        icon = Math.round(diameter * 0.232f);
        header = Math.round(diameter * 0.23f);
        gap = Math.round(diameter * 0.035f);
    }

    float scale(float rowCenter, int height, float columnOffset) {
        if (height <= 0) {
            return 1f;
        }
        float distance = Math.abs(rowCenter / height - 0.5f);
        float edge = Math.min(1f, Math.max(0f, (distance - 0.22f) / 0.28f));
        return 1f - edge * edge * (0.20f + 0.14f * Math.abs(columnOffset));
    }

    float offset(float scale, float columnOffset) {
        return step * (scale - 1f) * columnOffset * 0.65f;
    }
}
