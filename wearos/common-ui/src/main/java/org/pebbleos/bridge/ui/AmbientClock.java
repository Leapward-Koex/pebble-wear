package org.pebbleos.bridge.ui;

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
import java.util.TimeZone;
import org.pebbleos.bridge.AmbientStyle;

/** One renderer for the watch and the phone preview. It never schedules a refresh. */
public final class AmbientClock {
    private final Context context;
    private final Paint paint = new Paint();
    private final boolean preview;
    private AmbientStyle style;
    private Typeface digits;
    private String time, minutes, date, battery, details, world;
    private long minute = Long.MIN_VALUE;

    public AmbientClock(Context context) {
        this(context, false);
    }

    public AmbientClock(Context context, boolean preview) {
        this.context = context;
        this.preview = preview;
        paint.setTextAlign(Paint.Align.CENTER);
        configure(AmbientStyle.decode(AmbientStyle.DEFAULT));
    }

    public void configure(AmbientStyle style) {
        this.style = style;
        digits = switch (style.font()) {
            case LIGHT -> Typeface.create("sans-serif-light", Typeface.NORMAL);
            case MEDIUM -> Typeface.create("sans-serif-medium", Typeface.NORMAL);
            case MONO, PIXEL -> Typeface.MONOSPACE;
            case SERIF -> Typeface.SERIF;
        };
        reset();
    }

    public void reset() {
        minute = Long.MIN_VALUE;
    }

    private int batteryLevel() {
        if (preview) {
            return 78;
        }
        BatteryManager manager = context.getSystemService(BatteryManager.class);
        return manager == null ? -1 : manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }

    private static String join(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        return second.isEmpty() ? first : first + "   ·   " + second;
    }

    private void update(long now, boolean showDate, boolean showBattery) {
        Date instant = new Date(now);
        Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        boolean stacked = style.layout() == AmbientStyle.Layout.STACKED;
        boolean pixel = style.font() == AmbientStyle.Font.PIXEL;
        boolean twentyFour = DateFormat.is24HourFormat(context);
        String period = "";
        if (stacked || pixel) {
            String pattern = twentyFour ? "HH" : "h";
            time = new SimpleDateFormat(stacked ? pattern : pattern + ":mm", locale).format(instant);
            if (stacked) {
                minutes = new SimpleDateFormat("mm", locale).format(instant);
            }
            if (!twentyFour) {
                period = new SimpleDateFormat("a", locale).format(instant);
            }
        } else {
            time = DateFormat.getTimeFormat(context).format(instant);
        }
        date = "";
        if (showDate) {
            String pattern = DateFormat.getBestDateTimePattern(locale, style.dateLine().skeleton);
            date = new SimpleDateFormat(pattern, locale).format(instant);
        }
        date = join(period, date);
        battery = "";
        if (showBattery) {
            int level = batteryLevel();
            if (level >= 0 && level <= 100) {
                battery = NumberFormat.getPercentInstance(locale).format(level / 100.0);
            }
        }
        details = join(date, battery);
        world = "";
        if (!style.zone().isEmpty()) {
            var localTime = DateFormat.getTimeFormat(context);
            localTime.setTimeZone(TimeZone.getTimeZone(style.zone()));
            world = style.city() + "  " + localTime.format(instant);
        }
    }

    public void draw(Canvas canvas, int width, int height, boolean lowBit, boolean systemShift,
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
        int ink = style.ink().argb;
        paint.setColor(lowBit ? Color.WHITE : ink);
        boolean stacked = style.layout() == AmbientStyle.Layout.STACKED;
        boolean split = style.layout() == AmbientStyle.Layout.SPLIT;
        if (style.layout() == AmbientStyle.Layout.COMPACT) {
            size *= .76f;
        }
        String first = details.isEmpty() ? world : details;
        String second = details.isEmpty() ? "" : world;
        float firstOffset;
        float secondOffset;
        if (stacked) {
            float lift = first.isEmpty() ? 0 : second.isEmpty() ? .055f : .093f;
            drawDigits(canvas, time, centerX, centerY - size * (.107f + lift), size * .215f, size * .50f);
            drawDigits(canvas, minutes, centerX, centerY + size * (.107f - lift), size * .215f, size * .50f);
            firstOffset = .245f - lift;
            secondOffset = firstOffset + .083f;
        } else if (split) {
            if (world.isEmpty()) {
                first = date;
                second = battery;
            }
            drawDigits(canvas, time, centerX, centerY, size * .23f, size * .76f);
            firstOffset = -.19f;
            secondOffset = .19f;
        } else {
            float lift = first.isEmpty() ? 0 : second.isEmpty() ? .065f : .105f;
            drawDigits(canvas, time, centerX, centerY - size * lift, size * .23f, size * .76f);
            firstOffset = .20f - lift;
            secondOffset = firstOffset + .088f;
        }
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(lowBit ? Color.WHITE :
                Color.rgb(Color.red(ink) * 4 / 5, Color.green(ink) * 4 / 5, Color.blue(ink) * 4 / 5));
        if (!first.isEmpty()) {
            drawLine(canvas, first, centerX, centerY + size * firstOffset, size * .065f, size * .72f);
        }
        if (!second.isEmpty()) {
            drawLine(canvas, second, centerX, centerY + size * secondOffset, size * .061f, size * .65f);
        }
    }

    private void drawDigits(Canvas canvas, String value, float centerX, float centerY, float textSize, float limit) {
        if (style.font() == AmbientStyle.Font.PIXEL) {
            PixelDigits.draw(canvas, paint, value, centerX, centerY, textSize * .74f, limit);
        } else {
            drawLine(canvas, value, centerX, centerY, textSize, limit);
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
