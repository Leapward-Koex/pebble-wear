package org.pebbleos.wear;

import java.util.Arrays;
import org.pebbleos.bridge.WatchOptions;
import static org.pebbleos.wear.DisplayGeometry.GUEST;
import static org.pebbleos.wear.DisplayGeometry.LEGACY;

/** A local 180 px face, with the same fixed-point expansion as a legacy app in PebbleOS. */
public final class DisplaySample {
    private static final int SIDE = LEGACY;
    private static final int[] FACE = landscape();
    private static final int[] EXPANDED = expand();
    private static final int DARK = 0xff000055;
    private static final int LIGHT = 0xffffffff;

    private DisplaySample() {}

    public static double pixelPitch(int panel, String scaling, int spacing, boolean touchOnly) {
        boolean pinned = "inset".equals(scaling) && !touchOnly;
        boolean smooth = DisplayGeometry.smooth(scaling, pinned);
        int source = DisplayGeometry.sourceSize(true, smooth, spacing);
        return (double) DisplayGeometry.diameter(panel, scaling, true, pinned) / source;
    }

    public static int[] render(int panel, String scaling, String colour, int spacing, boolean touchOnly) {
        return render(panel, scaling, colour, spacing, touchOnly,
                WatchOptions.DEFAULT_GRID_COLOUR, WatchOptions.DEFAULT_GRID_OPACITY);
    }

    public static int[] render(int panel, String scaling, String colour, int spacing, boolean touchOnly,
                               int gridColour, int gridOpacity) {
        if (panel < GUEST || panel > 800 || !WatchOptions.validScaling(scaling)
                || !WatchOptions.validColour(colour) || !WatchOptions.validSpacing(spacing)
                || !WatchOptions.validGridColour(gridColour) || !WatchOptions.validGridOpacity(gridOpacity)) {
            throw new IllegalArgumentException("Invalid sample settings");
        }
        if (gridOpacity == 0) spacing = 0;
        boolean pinned = "inset".equals(scaling) && !touchOnly;
        boolean smooth = DisplayGeometry.smooth(scaling, pinned);
        int diameter = DisplayGeometry.diameter(panel, scaling, true, pinned);
        int source = DisplayGeometry.sourceSize(true, smooth, spacing);
        int output = Math.max(source, diameter);
        PixelScaler scaler = new PixelScaler(source, output, scaling, spacing, gridColour, gridOpacity);
        int[] palette = "raw".equals(colour) ? null : PebblePalette.create(colour);
        int[] image = scaler.render(source == GUEST ? EXPANDED : FACE, null, palette);
        if (diameter == panel) {
            return image;
        }
        int[] screen = new int[panel * panel];
        Arrays.fill(screen, 0xff000000);
        int start = DisplayGeometry.origin(panel, diameter);
        for (int row = Math.max(0, start); row < Math.min(panel, start + diameter); row++) {
            int offset = (row - start) * output / diameter * output;
            for (int column = Math.max(0, start); column < Math.min(panel, start + diameter); column++) {
                screen[row * panel + column] = image[offset + (column - start) * output / diameter];
            }
        }
        return screen;
    }

    private static int[] expand() {
        int step = (SIDE << 16) / GUEST;
        int[] expanded = new int[GUEST * GUEST];
        for (int row = 0; row < GUEST; row++) {
            for (int column = 0; column < GUEST; column++) {
                expanded[row * GUEST + column] = FACE[(row * step >>> 16) * SIDE + (column * step >>> 16)];
            }
        }
        return expanded;
    }

    private static int[] landscape() {
        int[] pixels = new int[SIDE * SIDE];
        for (int column = 0; column < SIDE; column++) {
            int summit = 74 + Math.abs(column - 65) * 3 / 4;
            int ridge = Math.min(94 + Math.abs(column - 145) / 2, 101 + Math.abs(column - 12) / 2);
            int distance = Math.abs(column - 114);
            for (int row = 0; row < SIDE; row++) {
                int colour = row < 65 ? 0xffaaffff : row < 78 ? 0xffffffaa : 0xffffaa55;
                int altitude = row - 93;
                if (distance * distance + altitude * altitude < 24 * 24) {
                    colour = 0xffff5555;
                }
                if (row >= summit) {
                    boolean sunny = column > 64 + (row - 74) / 4;
                    colour = sunny ? 0xffaaaaff : 0xff5555aa;
                    if (row < 90 + (column / 3) % 4 * 2) {
                        colour = sunny ? LIGHT : 0xffaaffff;
                    }
                }
                if (row >= ridge) {
                    colour = 0xff005555;
                }
                if (row >= 117) {
                    int ripple = (row * 17 + column / 11 * 3) % 10;
                    colour = ripple < 3 ? 0xff55ffff : 0xff55aaff;
                    if (distance < 10 + ripple && row % 3 != 0) {
                        colour = ripple < 4 ? LIGHT : 0xffffff55;
                    }
                    if (row > 174 - Math.abs(column - 90) / 2) {
                        colour = DARK;
                    }
                }
                pixels[row * SIDE + column] = colour;
            }
        }
        for (int position : new int[]{12, 26, 39, 48, 146, 159, 170}) {
            int foot = 170 - Math.abs(position - 90) / 2;
            int height = 26 + (position * 17) % 29;
            for (int level = 0; level < height; level++) {
                int width = 1 + level / 6 + level % 8 / 2;
                int center = (foot - height + level) * SIDE + position;
                Arrays.fill(pixels, center - width, center + width + 1, DARK);
            }
        }
        int[] digits = {14, 27, 27, 27, 27, 27, 14};
        int[] eight = {14, 27, 27, 14, 27, 27, 14};
        int[] one = {6, 14, 6, 6, 6, 6, 15};
        int[] colon = {0, 3, 3, 0, 3, 3, 0};
        int left = 38;
        for (int[] glyph : new int[][]{one, digits, colon, digits, eight}) {
            int width = glyph == colon ? 2 : 5;
            for (int row = 0; row < 28; row++) {
                for (int column = 0; column < width * 4; column++) {
                    if ((glyph[row / 4] & (1 << (width - 1 - column / 4))) != 0) {
                        pixels[(row + 29) * SIDE + left + column] = DARK;
                    }
                }
            }
            left += width * 4 + 4;
        }
        return pixels;
    }
}
