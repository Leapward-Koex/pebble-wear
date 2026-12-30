package org.pebbleos.bridge.ui;

import android.graphics.Canvas;
import android.graphics.Paint;

final class PixelDigits {
    private static final int[][] ROWS = {
            {14, 17, 19, 21, 25, 17, 14},
            {4, 12, 4, 4, 4, 4, 14},
            {14, 17, 1, 2, 4, 8, 31},
            {30, 1, 1, 14, 1, 1, 30},
            {2, 6, 10, 18, 31, 2, 2},
            {31, 16, 16, 30, 1, 1, 30},
            {14, 16, 16, 30, 17, 17, 14},
            {31, 1, 2, 4, 8, 8, 8},
            {14, 17, 17, 14, 17, 17, 14},
            {14, 17, 17, 15, 1, 1, 14},
            {0, 0, 1, 0, 1, 0, 0}
    };

    private PixelDigits() {}

    static void draw(Canvas canvas, Paint paint, String text, float centerX, float centerY, float height, float limit) {
        int columns = text.length() * 6 - (text.indexOf(':') >= 0 ? 5 : 1);
        float pitch = Math.min(height / 7, limit / columns);
        float start = centerX - pitch * columns / 2;
        float top = centerY - pitch * 3.5f;
        float mark = pitch * .90f;
        for (int index = 0; index < text.length(); index++) {
            int digit = Character.digit(text.charAt(index), 10);
            int width = digit < 0 ? 1 : 5;
            int[] rows = ROWS[digit < 0 ? 10 : digit];
            for (int row = 0; row < rows.length; row++) {
                float vertical = top + row * pitch;
                for (int column = 0; column < width; column++) {
                    if ((rows[row] & (1 << (width - column - 1))) != 0) {
                        float horizontal = start + column * pitch;
                        canvas.drawRect(horizontal, vertical, horizontal + mark, vertical + mark, paint);
                    }
                }
            }
            start += pitch * (width + 1);
        }
    }
}
