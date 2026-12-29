package org.pebbleos.wear;

import java.util.Arrays;

/** A separable filter. Each output pixel spans at most two source cells per axis. */
final class PixelScaler {
    private static final int GRID = 0xff1e2121;
    private static final int UNIT = 256;
    private static final int RED_BLUE = 0x00ff00ff;
    private static final int GREEN = 0x0000ff00;
    private final int sourceSize;
    private final int outputSize;
    private final Axis axis;
    private final int[] margin;
    private final int[] intermediate;
    private final int[] output;
    private final boolean[] dirty;
    private final int[] previous;
    private final int[] row;
    private boolean initial = true;

    PixelScaler(int sourceSize, int outputSize, String scaling, int spacing) {
        this.sourceSize = sourceSize;
        this.outputSize = outputSize;
        axis = new Axis(sourceSize, outputSize, scaling, spacing);
        margin = new int[outputSize];
        intermediate = new int[sourceSize * outputSize];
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

    static final class Axis {
        final int[] first;
        final int[] second;
        final int[] firstWeight;
        final int[] secondWeight;

        Axis(int sourceSize, int outputSize, String scaling, int spacing) {
            first = new int[outputSize];
            second = new int[outputSize];
            firstWeight = new int[outputSize];
            secondWeight = new int[outputSize];
            double step = (double) sourceSize / outputSize;
            double fill = 1 - spacing / 100.0;
            for (int position = 0; position < outputSize; position++) {
                double start = position * step;
                double end = (position + 1) * step;
                double center = (position + 0.5) * step;
                int index = (int) start;
                double left = Math.max(0, Math.min(end, index + fill) - start) / step;
                double right = Math.max(0, Math.min(end, index + 1 + fill) - (index + 1)) / step;
                double coverage = left + right;
                if ("nearest".equals(scaling)) {
                    index = (int) center;
                    left = coverage;
                } else if ("full".equals(scaling) || "inset".equals(scaling)) {
                    index = (int) Math.floor(center - 0.5);
                    left = coverage * (index + 1.5 - center);
                }
                first[position] = Math.max(0, index);
                second[position] = Math.min(sourceSize - 1, index + 1);
                firstWeight[position] = (int) Math.round(UNIT * left);
                secondWeight[position] = (int) Math.round(UNIT * coverage) - firstWeight[position];
            }
        }
    }

    // Packed red and blue lanes stay separate because the three weights sum to 256.
    private int mix(int start, int end, int position) {
        int left = axis.firstWeight[position];
        int right = axis.secondWeight[position];
        int gap = UNIT - left - right;
        int redBlue = (start & RED_BLUE) * left + (end & RED_BLUE) * right
                + (GRID & RED_BLUE) * gap + 0x00800080;
        int green = (start & GREEN) * left + (end & GREEN) * right + (GRID & GREEN) * gap + 0x00008000;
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
                intermediate[line + column] = mix(row[axis.first[column]], row[axis.second[column]], column);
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
                output[target + column] = mix(intermediate[top + column], intermediate[bottom + column], position);
            }
        }
        return output;
    }
}
