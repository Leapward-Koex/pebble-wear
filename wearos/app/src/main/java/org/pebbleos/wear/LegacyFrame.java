package org.pebbleos.wear;

import java.nio.IntBuffer;

final class LegacyFrame {
    private static final int GUEST_SIDE = 260;
    private static final int LEGACY_SIDE = 180;
    private static final int CENTER = GUEST_SIDE / 2;
    private static final int CHECK_RADIUS = CENTER - 3;
    private static final int MIN_EDGES = 8;
    private static final int STEP = (LEGACY_SIDE << 16) / GUEST_SIDE;
    private static final int[] REPEAT_SPANS = repeatSpans();
    private static final int[] SAMPLES = buildSampleIndices();

    private LegacyFrame() {}

    // PebbleOS truncates the 16.16 step before multiplying by the destination coordinate.
    private static int sourceCoordinate(int coordinate) {
        return (coordinate * STEP) >>> 16;
    }

    private static int[] repeatSpans() {
        int[] spans = new int[GUEST_SIDE];
        for (int coordinate = 1; coordinate < GUEST_SIDE; coordinate++) {
            if (sourceCoordinate(coordinate) == sourceCoordinate(coordinate - 1)) {
                int distance = Math.max(coordinate - CENTER, CENTER - (coordinate - 1));
                if (distance < CHECK_RADIUS) {
                    spans[coordinate] = (int) Math.sqrt(CHECK_RADIUS * CHECK_RADIUS - distance * distance);
                }
            }
        }
        return spans;
    }

    static boolean matches(int[] pixels) {
        return pixels != null && matchesBuffer(IntBuffer.wrap(pixels));
    }

    static boolean matchesBuffer(IntBuffer pixels) {
        return pixels.limit() == GUEST_SIDE * GUEST_SIDE
                && matchesAxis(pixels, GUEST_SIDE, 1) && matchesAxis(pixels, 1, GUEST_SIDE);
    }

    private static boolean matchesAxis(IntBuffer pixels, int step, int stride) {
        int leadingEdges = 0;
        int trailingEdges = 0;
        for (int index = 0; index < GUEST_SIDE; index++) {
            int coordinate = (CENTER + index) % GUEST_SIDE;
            int span = REPEAT_SPANS[coordinate];
            if (span == 0) {
                continue;
            }
            int start = coordinate * step + (CENTER - span) * stride;
            int end = coordinate * step + (CENTER + span) * stride;
            boolean checkEdges = leadingEdges < MIN_EDGES || trailingEdges < MIN_EDGES;
            boolean leading = false;
            boolean trailing = false;
            for (int position = start; position <= end; position += stride) {
                int color = pixels.get(position);
                if (color != pixels.get(position - step)) {
                    return false;
                }
                // Require distinct edges on both sides of repeated lines to reject flat or shifted frames.
                if (checkEdges) {
                    leading |= color != pixels.get(position - 2 * step);
                    trailing |= color != pixels.get(position + step);
                }
            }
            if (leading) {
                leadingEdges++;
            }
            if (trailing) {
                trailingEdges++;
            }
        }
        return leadingEdges >= MIN_EDGES && trailingEdges >= MIN_EDGES;
    }

    private static int[] buildSampleIndices() {
        int[] axis = new int[LEGACY_SIDE];
        for (int coordinate = 0; coordinate < GUEST_SIDE; coordinate++) {
            int source = sourceCoordinate(coordinate);
            // Prefer the inward copy where the round mask may have clipped its twin.
            if (coordinate <= CENTER || source != sourceCoordinate(coordinate - 1)) {
                axis[source] = coordinate;
            }
        }
        int[] samples = new int[LEGACY_SIDE * LEGACY_SIDE];
        for (int row = 0; row < LEGACY_SIDE; row++) {
            for (int column = 0; column < LEGACY_SIDE; column++) {
                samples[row * LEGACY_SIDE + column] = axis[row] * GUEST_SIDE + axis[column];
            }
        }
        return samples;
    }

    /** Shared read-only offsets for the 180 x 180 source in row-major order. */
    static int[] sampleIndices() {
        return SAMPLES;
    }
}
