package org.pebbleos.bridge;

import java.time.DateTimeException;
import java.time.ZoneId;

public record AmbientStyle(Layout layout, Font font, Ink ink, DateLine dateLine, String zone) {
    public static final String KEY = "aodStyle";
    public static final String DEFAULT = "CLASSIC|LIGHT|WHITE|DAY_DATE|";

    public enum Layout { CLASSIC, COMPACT, SPLIT, STACKED }
    public enum Font { LIGHT, MEDIUM, MONO, SERIF, PIXEL }
    public enum DateLine {
        DAY_DATE("EEEMMMd"), DATE("MMMd"), WEEKDAY("EEEE"), NUMERIC("Md");

        public final String skeleton;

        DateLine(String skeleton) {
            this.skeleton = skeleton;
        }
    }
    public enum Ink {
        WHITE(0xffffffff), MIST(0xffc4cbd2), MINT(0xff86edbe), ICE(0xff8dcfff),
        AMBER(0xffffc26b), CORAL(0xffff998a);

        public final int argb;

        Ink(int argb) {
            this.argb = argb;
        }
    }

    public String encode() {
        return layout.name() + "|" + font.name() + "|" + ink.name() + "|" + dateLine.name() + "|" + zone;
    }

    public String city() {
        return zone.substring(zone.lastIndexOf('/') + 1).replace('_', ' ');
    }

    public static boolean valid(String value) {
        return parse(value) != null;
    }

    public static AmbientStyle decode(String value) {
        AmbientStyle style = parse(value);
        return style != null ? style : parse(DEFAULT);
    }

    private static AmbientStyle parse(String value) {
        if (value == null || value.length() > 128) {
            return null;
        }
        String[] fields = value.split("\\|", -1);
        if (fields.length != 5) {
            return null;
        }
        String zone = fields[4];
        try {
            if (!zone.isEmpty() && !"UTC".equals(zone)) {
                if (zone.indexOf('/') < 1 || !ZoneId.of(zone).getId().equals(zone)) {
                    return null;
                }
            }
            return new AmbientStyle(Layout.valueOf(fields[0]), Font.valueOf(fields[1]),
                    Ink.valueOf(fields[2]), DateLine.valueOf(fields[3]), zone);
        } catch (IllegalArgumentException | DateTimeException invalid) {
            return null;
        }
    }
}
