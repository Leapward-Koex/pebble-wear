package org.pebbleos.wear;

import java.util.Arrays;
import org.pebbleos.bridge.WatchOptions;

/** A separable filter. Each output pixel spans at most two source cells per axis. */
final class PixelScaler {
    private static final int UNIT = 256;
    private static final int RED_BLUE = 0x00ff00ff;
    private static final int GREEN = 0x0000ff00;
    private final int sourceSize;
    private final int outputSize;
    private final Axis axis;
    private final int gridColour;
    private final int opacity;
    private final int[] margin;
    private final int[] intermediate;
    private final int[] underlay;
    private final int[] output;
    private final boolean[] dirty;
    private final int[] previous;
    private final int[] row;
    private boolean initial = true;

    PixelScaler(int sourceSize, int outputSize, String scaling, int spacing) {
        this(sourceSize, outputSize, scaling, spacing,
                WatchOptions.DEFAULT_GRID_COLOUR, WatchOptions.DEFAULT_GRID_OPACITY);
    }

    PixelScaler(int sourceSize, int outputSize, String scaling, int spacing, int gridColour, int gridOpacity) {
        this.sourceSize = sourceSize;
        this.outputSize = outputSize;
        this.gridColour = gridColour;
        opacity = opacityWeight(gridOpacity);
        axis = new Axis(sourceSize, outputSize, scaling, gridOpacity == 0 ? 0 : spacing);
        margin = new int[outputSize];
        intermediate = new int[sourceSize * outputSize];
        underlay = spacing > 0 && opacity > 0 && opacity < UNIT ? new int[intermediate.length] : null;
        output = new int[outputSize * outputSize];
        Arrays.fill(output, 0xff000000);
        dirty = new boolean[sourceSize];
        previous = new int[sourceSize * sourceSize];
        row = new int[sourceSize];
        double radius = outputSize / 2.0;
        for (int position = 0; position < outputSize; position++) {
            double distance = position + 0.5 - radius;
            margin[position] = (int) Math.ceil(radius - Math.sqrt(radius * radius - distance * distance) - 0.5);
        }
    }

    static int opacityWeight(int percent) {
        return (percent * UNIT + 50) / 100;
    }

    static final class Axis {
        final int[] first;
        final int[] second;
        final int[] firstWeight;
        final int[] secondWeight;
        final int[] baseWeight;

        private static double overlap(double start, double left, double right) {
            return Math.max(0, Math.min(start + 1, right) - Math.max(start, left));
        }

        Axis(int sourceSize, int outputSize, String scaling, int spacing) {
            first = new int[outputSize];
            second = new int[outputSize];
            firstWeight = new int[outputSize];
            secondWeight = new int[outputSize];
            baseWeight = new int[outputSize];
            double pitch = (double) outputSize / sourceSize;
            double halfGap = pitch * spacing / 200.0;
            // At exactly 2×, a centred gap on a panel edge would dim both samples equally.
            // Align the artwork and its seams together on alternating panel samples.
            double phase = spacing > 0 && outputSize == 2 * sourceSize ? 0.5 : 0;
            boolean nearest = "nearest".equals(scaling);
            boolean smooth = "full".equals(scaling) || "inset".equals(scaling);
            for (int position = 0; position < outputSize; position++) {
                double start = position - phase;
                double center = (start + 0.5) * sourceSize / outputSize;
                int index = (int) Math.floor(start / pitch);
                double edge = (index + 1) * pitch;
                double left = overlap(start, edge - pitch + halfGap, edge - halfGap);
                double right = overlap(start, edge + halfGap, edge + pitch - halfGap);
                double coverage = left + right;
                // Sample the artwork under a translucent line at the same phase as the grid.
                double base = overlap(start, edge - pitch, edge);
                if (nearest) {
                    // Only quantise the colour. Rounding the gap would merge adjacent seams.
                    index = (int) center;
                    left = coverage;
                    base = 1;
                } else if (smooth) {
                    index = (int) Math.floor(center - 0.5);
                    base = index + 1.5 - center;
                    left = coverage * base;
                }
                first[position] = Math.max(0, index);
                second[position] = Math.min(sourceSize - 1, index + 1);
                firstWeight[position] = (int) Math.round(UNIT * left);
                secondWeight[position] = (int) Math.round(UNIT * coverage) - firstWeight[position];
                baseWeight[position] = (int) Math.round(UNIT * base);
            }
        }
    }

    // Packed red and blue lanes stay separate because the three weights sum to 256.
    private int mix(int start, int end, int position) {
        return mix(start, end, axis.firstWeight[position], axis.secondWeight[position]);
    }

    private int mix(int start, int end, int left, int right) {
        int gap = UNIT - left - right;
        int redBlue = (start & RED_BLUE) * left + (end & RED_BLUE) * right
                + (gridColour & RED_BLUE) * gap + 0x00800080;
        int green = (start & GREEN) * left + (end & GREEN) * right + (gridColour & GREEN) * gap + 0x00008000;
        return 0xff000000 | ((redBlue >>> 8) & RED_BLUE) | ((green >>> 8) & GREEN);
    }

    int[] render(int[] frame, int[] samples, int[] palette) {
        for (int sourceRow = 0; sourceRow < sourceSize; sourceRow++) {
            int offset = sourceRow * sourceSize;
            boolean changed = initial;
            for (int column = 0; column < sourceSize; column++) {
                int index = offset + column;
                int pixel = frame[samples == null ? index : samples[index]];
                if (pixel != previous[index]) {
                    previous[index] = pixel;
                    changed = true;
                }
            }
            dirty[sourceRow] = changed;
            if (!changed) {
                continue;
            }
            for (int column = 0; column < sourceSize; column++) {
                int pixel = previous[offset + column];
                if (palette != null) {
                    int phase = ((sourceRow & 3) << 2) | (column & 3);
                    int code = ((pixel >>> 18) & 48) | ((pixel >>> 12) & 12) | ((pixel >>> 6) & 3);
                    pixel = palette[phase * 64 + code];
                }
                row[column] = pixel;
            }
            int line = sourceRow * outputSize;
            for (int column = 0; column < outputSize; column++) {
                int first = row[axis.first[column]];
                int second = row[axis.second[column]];
                intermediate[line + column] = mix(first, second, column);
                if (underlay != null) {
                    int base = axis.baseWeight[column];
                    underlay[line + column] = mix(first, second, base, UNIT - base);
                }
            }
        }
        initial = false;
        for (int position = 0; position < outputSize; position++) {
            if (!dirty[axis.first[position]] && !dirty[axis.second[position]]) {
                continue;
            }
            int top = axis.first[position] * outputSize;
            int bottom = axis.second[position] * outputSize;
            int target = position * outputSize;
            int end = outputSize - margin[position];
            for (int column = margin[position]; column < end; column++) {
                int result = mix(intermediate[top + column], intermediate[bottom + column], position);
                if (underlay != null) {
                    // Apply opacity once so horizontal and vertical lines don't stack at crossings.
                    int base = axis.baseWeight[position];
                    int art = mix(underlay[top + column], underlay[bottom + column], base, UNIT - base);
                    result = mix(result, art, opacity, UNIT - opacity);
                }
                output[target + column] = result;
            }
        }
        return output;
    }
}
