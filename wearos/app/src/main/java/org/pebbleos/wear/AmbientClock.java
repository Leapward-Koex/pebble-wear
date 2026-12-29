package org.pebbleos.wear;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.text.format.DateFormat;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class AmbientClock {
    private final Context context;
    private final Paint paint = new Paint();
    private final Typeface digits = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private String time;
    private String details;
    private long minute = Long.MIN_VALUE;

    AmbientClock(Context context) {
        this.context = context;
        paint.setTextAlign(Paint.Align.CENTER);
    }

    void reset() {
        minute = Long.MIN_VALUE;
    }

    private void update(long now, boolean showDate, boolean showBattery) {
        Date instant = new Date(now);
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        time = DateFormat.getTimeFormat(context).format(instant);
        details = "";
        if (showDate) {
            String pattern = DateFormat.getBestDateTimePattern(locale, "EEEMMMd");
            details = new SimpleDateFormat(pattern, locale).format(instant);
        }
        if (showBattery) {
            BatteryManager battery = context.getSystemService(BatteryManager.class);
            int level = battery == null ? -1 : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (level >= 0 && level <= 100) {
                String percent = NumberFormat.getPercentInstance(locale).format(level / 100.0);
                details = details.isEmpty() ? percent : details + "   ·   " + percent;
            }
        }
    }

    void draw(Canvas canvas, int width, int height, boolean lowBit, boolean systemShift,
              boolean showDate, boolean showBattery) {
        long now = System.currentTimeMillis();
        long currentMinute = Math.floorDiv(now, 60000L);
        if (currentMinute != minute) {
            update(now, showDate, showBattery);
            minute = currentMinute;
        }
        float size = Math.min(width, height);
        float centerX = width / 2f + (systemShift ? 0 : Math.floorMod(minute, 7L) - 3);
        float centerY = height / 2f + (systemShift ? 0 : Math.floorMod(minute * 3, 7L) - 3);
        paint.setAntiAlias(!lowBit);
        paint.setTypeface(digits);
        paint.setColor(Color.WHITE);
        drawLine(canvas, time, centerX, centerY - (details.isEmpty() ? 0 : size * .065f), size * .23f, size * .76f);
        if (!details.isEmpty()) {
            paint.setTypeface(Typeface.DEFAULT);
            paint.setColor(lowBit ? Color.WHITE : 0xffcccccc);
            drawLine(canvas, details, centerX, centerY + size * .135f, size * .065f, size * .72f);
        }
    }

    private void drawLine(Canvas canvas, String text, float centerX, float centerY, float textSize, float limit) {
        paint.setTextSize(textSize);
        float measured = paint.measureText(text);
        if (measured > limit) {
            paint.setTextSize(textSize * limit / measured);
        }
        canvas.drawText(text, centerX, centerY - (paint.ascent() + paint.descent()) / 2f, paint);
    }
}
