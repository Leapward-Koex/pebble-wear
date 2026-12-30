package org.pebbleos.wear;

final class DisplayGeometry {
    static final int GUEST = 260;
    static final int LEGACY = 180;

    private DisplayGeometry() {}

    static boolean smooth(String scaling, boolean pinned) {
        return pinned || "inset".equals(scaling) || "full".equals(scaling);
    }

    static int sourceSize(boolean legacy, boolean smooth, int spacing) {
        // A grid must not split the duplicate rows and columns of an expanded face.
        return legacy && (!smooth || spacing > 0) ? LEGACY : GUEST;
    }

    static int diameter(int panel, String scaling, boolean legacy, boolean pinned) {
        if (pinned) {
            return Math.round(panel * .82f);
        }
        if (legacy && "double".equals(scaling)) {
            return LEGACY * 2;
        }
        if (legacy && "triple".equals(scaling)) {
            return LEGACY * 3;
        }
        return panel;
    }

    static int origin(int panel, int diameter) {
        return Math.floorDiv(panel - diameter, 2);
    }
}
