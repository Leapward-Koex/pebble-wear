package org.pebbleos.wear;

final class PebblePalette {
    // Pebble Sunlight palette in RGB222 order, published in the Pebble SDK image guide.
    // https://developer.rebble.io/guides/app-resources/images/
    private static final int[] SUNLIGHT = {
        0xff000000, 0xff001e41, 0xff004387, 0xff0068ca, 0xff2b4a2c, 0xff27514f, 0xff16638d, 0xff007dce,
        0xff5e9860, 0xff5c9b72, 0xff57a5a2, 0xff4cb4db, 0xff8ee391, 0xff8ee69e, 0xff8aebc0, 0xff84f5f1,
        0xff4a161b, 0xff482748, 0xff40488a, 0xff2f6bcc, 0xff564e36, 0xff545454, 0xff4f6790, 0xff4180d0,
        0xff759a64, 0xff759d76, 0xff71a6a4, 0xff69b5dd, 0xff9ee594, 0xff9de7a0, 0xff9becc2, 0xff95f6f2,
        0xff99353f, 0xff983e5a, 0xff955694, 0xff8f74d2, 0xff9d5b4d, 0xff9d6064, 0xff9a7099, 0xff9587d5,
        0xffafa072, 0xffaea382, 0xffababab, 0xffa7bae2, 0xffc9e89d, 0xffc9eaa7, 0xffc7f0c8, 0xffc3f9f7,
        0xffe35462, 0xffe25874, 0xffe16aa3, 0xffde83dc, 0xffe66e6b, 0xffe6727c, 0xffe37fa7, 0xffe194df,
        0xfff1aa86, 0xfff1ad93, 0xffefb5b8, 0xffecc3eb, 0xffffeeab, 0xfffff1b5, 0xfffff6d3, 0xffffffff
    };
    private static final int[] BAYER = {
        0, 8, 2, 10,
        12, 4, 14, 6,
        3, 11, 1, 9,
        15, 7, 13, 5
    };

    private PebblePalette() {}

    /** Indexed by the row-major position in a 4 × 4 tile, then the six-bit RGB222 code. */
    static int[] create(String colour) {
        int[] palette = new int[BAYER.length * SUNLIGHT.length];
        boolean monochrome = "mono".equals(colour);
        for (int code = 0; code < SUNLIGHT.length; code++) {
            int corrected = SUNLIGHT[code];
            int red = (corrected >> 16) & 255;
            int green = (corrected >> 8) & 255;
            int blue = corrected & 255;
            double luminance = red * 0.2126 + green * 0.7152 + blue * 0.0722;
            if (monochrome) {
                for (int phase = 0; phase < BAYER.length; phase++) {
                    int level = (int) Math.floor(luminance / 85 + (BAYER[phase] + 0.5) / 16) * 85;
                    palette[phase * SUNLIGHT.length + code] = paperTint(level, level, level);
                }
            } else if ("raw".equals(colour)) {
                palette[code] = opaque((code >> 4) * 85, ((code >> 2) & 3) * 85, (code & 3) * 85);
            } else if ("paper".equals(colour)) {
                double grey = luminance * 0.13;
                palette[code] = paperTint(red * 0.87 + grey, green * 0.87 + grey, blue * 0.87 + grey);
            } else {
                palette[code] = corrected;
            }
        }
        if (!monochrome) {
            for (int phase = 1; phase < BAYER.length; phase++) {
                System.arraycopy(palette, 0, palette, phase * SUNLIGHT.length, SUNLIGHT.length);
            }
        }
        return palette;
    }

    private static int paperTint(double red, double green, double blue) {
        return opaque(tint(red, 33, 225), tint(green, 40, 225), tint(blue, 43, 210));
    }

    private static int tint(double value, int ink, int paper) {
        // Match the preview's Uint8ClampedArray rounding, including ties to even.
        return (int) Math.rint(ink + value * (paper - ink) / 255);
    }

    private static int opaque(int red, int green, int blue) {
        return 0xff000000 | (red << 16) | (green << 8) | blue;
    }
}
