package org.pebbleos.wear;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import org.pebbleos.bridge.WatchOptions;

/** Interactive rendering only. Ambient mode retains the unmodified guest bitmap. */
final class DisplayRenderer {
    private static final int GUEST = 260;
    private static final int LEGACY = 180;
    private String scaling = WatchOptions.DEFAULT_SCALING;
    private String colour = WatchOptions.DEFAULT_COLOUR;
    private int spacing = WatchOptions.DEFAULT_SPACING;
    private int[] pixels;
    private int[] palette;
    private long generation = Long.MIN_VALUE;
    private boolean legacy;
    private boolean detected;
    private Surface guestSurface;
    private Surface legacySurface;

    boolean configure(String scaling, String colour, int spacing) {
        if (this.scaling.equals(scaling) && this.colour.equals(colour) && this.spacing == spacing) {
            return false;
        }
        this.scaling = scaling;
        this.colour = colour;
        this.spacing = spacing;
        palette = null;
        guestSurface = null;
        legacySurface = null;
        return true;
    }

    boolean inset() {
        return "inset".equals(scaling);
    }

    void draw(Canvas canvas, Paint paint, Bitmap frame, long version, int width, int height,
              boolean pinned, RectF display) {
        int panel = Math.min(width, height);
        float diameter = pinned ? panel * .82f : panel;
        boolean smooth = pinned || inset() || "full".equals(scaling);
        boolean passthrough = smooth && spacing == 0 && "raw".equals(colour);
        Bitmap rendered = frame;
        if (!passthrough) {
            if (pixels == null) {
                pixels = new int[GUEST * GUEST];
            }
            if (generation != version) {
                frame.getPixels(pixels, 0, GUEST, 0, 0, GUEST, GUEST);
                generation = version;
                detected = false;
            }
            if (!smooth && !detected) {
                legacy = LegacyFrame.matches(pixels);
                detected = true;
            }
            boolean direct = !smooth && legacy;
            if (direct && "double".equals(scaling)) {
                diameter = LEGACY * 2;
            } else if (direct && "triple".equals(scaling)) {
                diameter = LEGACY * 3;
            }
            int side = direct ? LEGACY : GUEST;
            int size = Math.max(side, Math.round(diameter));
            if (palette == null && !"raw".equals(colour)) {
                palette = PebblePalette.create(colour);
            }
            Surface surface = direct ? legacySurface : guestSurface;
            String mode = smooth ? "full" : scaling;
            if (surface == null || surface.size != size || !surface.mode.equals(mode)) {
                surface = new Surface(side, size, mode, spacing);
                if (direct) {
                    legacySurface = surface;
                } else {
                    guestSurface = surface;
                }
            }
            if (surface.generation != version) {
                int[] result = surface.scaler.render(pixels, direct ? LegacyFrame.sampleIndices() : null, palette);
                surface.bitmap.setPixels(result, 0, size, 0, 0, size, size);
                surface.generation = version;
            }
            rendered = surface.bitmap;
        }
        display.set((width - diameter) / 2, (height - diameter) / 2,
                (width + diameter) / 2, (height + diameter) / 2);
        paint.setFilterBitmap(passthrough || diameter < GUEST);
        canvas.drawBitmap(rendered, null, display, paint);
    }

    private static final class Surface {
        final int size;
        final String mode;
        final Bitmap bitmap;
        final PixelScaler scaler;
        long generation = Long.MIN_VALUE;

        Surface(int side, int size, String mode, int spacing) {
            this.size = size;
            this.mode = mode;
            bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            scaler = new PixelScaler(side, size, mode, spacing);
        }
    }
}
