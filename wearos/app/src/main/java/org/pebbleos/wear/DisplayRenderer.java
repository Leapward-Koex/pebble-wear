package org.pebbleos.wear;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.util.Log;
import org.pebbleos.bridge.WatchOptions;
import static org.pebbleos.wear.DisplayGeometry.GUEST;
import static org.pebbleos.wear.DisplayGeometry.LEGACY;

/** Interactive rendering only. Ambient mode retains the unmodified guest bitmap. */
final class DisplayRenderer {
    private String scaling = WatchOptions.DEFAULT_SCALING;
    private String colour = WatchOptions.DEFAULT_COLOUR;
    private int spacing = WatchOptions.DEFAULT_SPACING;
    private int gridColour = WatchOptions.DEFAULT_GRID_COLOUR;
    private int gridOpacity = WatchOptions.DEFAULT_GRID_OPACITY;
    private int[] pixels;
    private int[] palette;
    private long generation = Long.MIN_VALUE;
    private Surface guestSurface;
    private Surface legacySurface;
    private DisplayShader shader;
    private boolean shaderFailed;

    boolean configure(String scaling, String colour, int spacing, int gridColour, int gridOpacity) {
        if (gridOpacity == 0) spacing = 0;
        if (this.scaling.equals(scaling) && this.colour.equals(colour) && this.spacing == spacing
                && this.gridColour == gridColour && this.gridOpacity == gridOpacity) {
            return false;
        }
        this.scaling = scaling;
        this.colour = colour;
        this.spacing = spacing;
        this.gridColour = gridColour;
        this.gridOpacity = gridOpacity;
        palette = null;
        shader = null;
        guestSurface = null;
        legacySurface = null;
        return true;
    }

    boolean inset() {
        return "inset".equals(scaling);
    }

    private void readFrame(Bitmap frame, long version) {
        if (generation != version) {
            if (pixels == null) {
                pixels = new int[GUEST * GUEST];
            }
            frame.getPixels(pixels, 0, GUEST, 0, 0, GUEST, GUEST);
            generation = version;
        }
    }

    void draw(Canvas canvas, Paint paint, Bitmap frame, long version, boolean legacy, int width, int height,
              boolean pinned, RectF display) {
        int panel = Math.min(width, height);
        int diameter = DisplayGeometry.diameter(panel, scaling, legacy, pinned);
        int left = DisplayGeometry.origin(width, diameter);
        int top = DisplayGeometry.origin(height, diameter);
        display.set(left, top, left + diameter, top + diameter);
        boolean smooth = DisplayGeometry.smooth(scaling, pinned);
        boolean passthrough = smooth && spacing == 0 && "raw".equals(colour);
        Bitmap rendered = frame;
        if (!passthrough) {
            int side = DisplayGeometry.sourceSize(legacy, smooth, spacing);
            boolean direct = side == LEGACY;
            int size = Math.max(side, diameter);
            if (palette == null && !"raw".equals(colour)) {
                palette = PebblePalette.create(colour);
            }
            String mode = smooth ? "full" : scaling;
            if (Build.VERSION.SDK_INT >= 33 && !shaderFailed && diameter >= side
                    && canvas.isHardwareAccelerated()) {
                try {
                    if (shader == null) {
                        shader = new DisplayShader(palette, gridColour, gridOpacity);
                    }
                    shader.draw(canvas, frame, version, display, side, size, mode, spacing);
                    return;
                } catch (RuntimeException failure) {
                    shaderFailed = true;
                    shader = null;
                    Log.w("DisplayRenderer", "Using software pixel scaling", failure);
                }
            }
            readFrame(frame, version);
            Surface surface = direct ? legacySurface : guestSurface;
            if (surface == null || surface.size != size || !surface.mode.equals(mode)) {
                surface = new Surface(side, size, mode, spacing, gridColour, gridOpacity);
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
        paint.setFilterBitmap(passthrough || diameter < rendered.getWidth());
        canvas.drawBitmap(rendered, null, display, paint);
    }

    private static final class Surface {
        final int size;
        final String mode;
        final Bitmap bitmap;
        final PixelScaler scaler;
        long generation = Long.MIN_VALUE;

        Surface(int side, int size, String mode, int spacing, int gridColour, int gridOpacity) {
            this.size = size;
            this.mode = mode;
            bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            scaler = new PixelScaler(side, size, mode, spacing, gridColour, gridOpacity);
        }
    }
}
