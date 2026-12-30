package org.pebbleos.wear;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Half;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

@TargetApi(33)
final class DisplayShader {
    private static final String PROGRAM = """
            uniform shader frame;
            uniform shader axis;
            uniform shader palette;
            uniform float raw;
            uniform float size;
            uniform float3 grid;
            uniform float opacity;

            float3 colour(float2 indices) {
                float2 location = floor(indices * 0.25);
                float3 pixel = floor(float3(frame.eval(location + 0.5).rgb) * 255.0 + 0.5);
                if (raw > 0.5) {
                    return pixel;
                }
                float code = dot(floor(pixel / 64.0), float3(16, 4, 1));
                float phase = dot(indices - location * 4.0, float2(1, 4));
                return floor(float3(palette.eval(float2(code, phase) + 0.5).rgb) * 255.0 + 0.5);
            }

            float3 blendCells(float3 first, float3 second, float2 weights) {
                return floor(grid + (first - grid) * weights.x + (second - grid) * weights.y + 0.5);
            }

            half4 main(float2 position) {
                float2 center = floor(position) + 0.5;
                float2 delta = center - size * 0.5;
                if (dot(delta, delta) > size * size * 0.25) {
                    return half4(0, 0, 0, 1);
                }
                float4 horizontal = float4(axis.eval(float2(center.x, 0.5)));
                float4 vertical = float4(axis.eval(float2(center.y, 0.5)));
                float2 columns = horizontal.xy * 2048.0;
                float2 rows = vertical.xy * 2048.0;
                float3 a = colour(float2(columns.x, rows.x));
                float3 b = colour(float2(columns.y, rows.x));
                float3 c = colour(float2(columns.x, rows.y));
                float3 d = colour(float2(columns.y, rows.y));
                float3 top = blendCells(a, b, horizontal.zw);
                float3 bottom = blendCells(c, d, horizontal.zw);
                float3 result = blendCells(top, bottom, vertical.zw);
                if (opacity < 1.0) {
                    float x = axis.eval(float2(center.x, 1.5)).x;
                    float y = axis.eval(float2(center.y, 1.5)).x;
                    float3 upper = floor(mix(b, a, x) + 0.5);
                    float3 lower = floor(mix(d, c, x) + 0.5);
                    float3 art = floor(mix(lower, upper, y) + 0.5);
                    result = floor(mix(art, result, opacity) + 0.5);
                }
                return half4(result / 255.0, 1);
            }
            """;

    private final RuntimeShader shader = new RuntimeShader(PROGRAM);
    private final Paint paint = new Paint();
    private final int gridOpacity;
    private int sourceSize;
    private int outputSize;
    private int axisSpacing;
    private String mode;
    private long generation = Long.MIN_VALUE;

    DisplayShader(int[] palette, int gridColour, int gridOpacity) {
        this.gridOpacity = gridOpacity;
        shader.setFloatUniform("grid", (gridColour >> 16) & 255, (gridColour >> 8) & 255, gridColour & 255);
        shader.setFloatUniform("raw", palette == null ? 1f : 0f);
        Bitmap colours = palette == null ? Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                : Bitmap.createBitmap(palette, 64, 16, Bitmap.Config.ARGB_8888);
        shader.setInputBuffer("palette", nearest(colours));
        paint.setShader(shader);
    }

    private static BitmapShader nearest(Bitmap bitmap) {
        BitmapShader sampler = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        sampler.setFilterMode(BitmapShader.FILTER_MODE_NEAREST);
        return sampler;
    }

    // A half float stores the guest coordinate and two dither phase bits exactly.
    private static short coordinate(int source, int[] samples) {
        int guest = samples == null ? source : samples[source] % 260;
        return Half.toHalf((guest * 4 + (source & 3)) / 2048f);
    }

    // Write the 16-bit representation directly into the RGBA_F16 buffer.
    private static short weightBits(int weight) {
        return Half.toHalf(weight / 256f);
    }

    private static Bitmap axisBitmap(int side, int size, String mode, int spacing, boolean translucent) {
        PixelScaler.Axis axis = new PixelScaler.Axis(side, size, mode, spacing);
        int[] samples = side == 180 ? LegacyFrame.sampleIndices() : null;
        Bitmap bitmap = Bitmap.createBitmap(size, translucent ? 2 : 1, Bitmap.Config.RGBA_F16);
        ByteBuffer values = ByteBuffer.allocate(bitmap.getByteCount()).order(ByteOrder.nativeOrder());
        for (int position = 0; position < size; position++) {
            values.putShort(coordinate(axis.first[position], samples));
            values.putShort(coordinate(axis.second[position], samples));
            values.putShort(weightBits(axis.firstWeight[position]));
            values.putShort(weightBits(axis.secondWeight[position]));
        }
        if (translucent) {
            // Only a translucent grid needs a second row for the artwork underneath.
            for (int weight : axis.baseWeight) {
                values.putShort(weightBits(weight)).putShort((short) 0).putInt(0);
            }
        }
        values.rewind();
        bitmap.copyPixelsFromBuffer(values);
        return bitmap;
    }

    void draw(Canvas canvas, Bitmap frame, long version, RectF display, int side, int size,
              String scaling, int spacing) {
        if (gridOpacity == 0) spacing = 0;
        if (sourceSize != side || outputSize != size || !scaling.equals(mode) || axisSpacing != spacing) {
            float opacity = spacing == 0 ? 1f : PixelScaler.opacityWeight(gridOpacity) / 256f;
            shader.setFloatUniform("opacity", opacity);
            shader.setInputBuffer("axis", nearest(axisBitmap(side, size, scaling, spacing, opacity < 1f)));
            shader.setFloatUniform("size", size);
            sourceSize = side;
            outputSize = size;
            axisSpacing = spacing;
            mode = scaling;
        }
        if (generation != version) {
            shader.setInputBuffer("frame", nearest(frame));
            generation = version;
        }
        canvas.save();
        try {
            canvas.translate(display.left, display.top);
            canvas.scale(display.width() / size, display.height() / size);
            canvas.drawRect(0, 0, size, size, paint);
        } finally {
            canvas.restore();
        }
    }
}
