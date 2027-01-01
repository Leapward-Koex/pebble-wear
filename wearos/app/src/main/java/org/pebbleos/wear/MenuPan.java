package org.pebbleos.wear;

/** Start vertical drags sooner in the built-in menus without changing coordinates in watchapps. */
final class MenuPan {
    private static final int START_DISTANCE = 6;
    private static final int GUEST_START = 12;
    // PebbleOS requires |dy| > 2 * |dx| at the synthetic start, even for a long first move.
    private static final int MAX_ANCHOR_DRIFT = (GUEST_START - 1) / 2;
    private int startX;
    private int startY;
    private boolean candidate;
    private int offset;

    void begin(boolean systemMenu, int horizontal, int vertical) {
        startX = horizontal;
        startY = vertical;
        candidate = systemMenu;
        offset = 0;
    }

    int move(int horizontal, int vertical) {
        if (candidate) {
            int distanceX = Math.abs(horizontal - startX);
            int distanceY = Math.abs(vertical - startY);
            if (distanceX >= START_DISTANCE && distanceX > distanceY) {
                candidate = false;
            } else if (distanceY >= START_DISTANCE && distanceY >= distanceX * 2) {
                int direction = Integer.signum(vertical - startY);
                candidate = false;
                offset = direction * (GUEST_START - START_DISTANCE);
                return clamp(startY + direction * GUEST_START);
            }
        }
        return -1;
    }

    int anchorX(int horizontal) {
        return Math.max(startX - MAX_ANCHOR_DRIFT, Math.min(startX + MAX_ANCHOR_DRIFT, horizontal));
    }

    int adjusted(int vertical) {
        return clamp(vertical + offset);
    }

    private static int clamp(int coordinate) {
        return Math.max(0, Math.min(DisplayGeometry.GUEST - 1, coordinate));
    }
}
