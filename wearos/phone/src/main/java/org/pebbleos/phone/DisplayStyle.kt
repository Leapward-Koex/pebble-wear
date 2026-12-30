package org.pebbleos.phone

import com.google.android.gms.wearable.DataMap
import org.pebbleos.bridge.WatchOptions

internal val scaleNames = linkedMapOf(
    "area" to "Direct · Area",
    "nearest" to "Direct · Nearest",
    "full" to "Fullscreen · Smooth",
    "inset" to "Original · Inset",
    "double" to "2× centred",
    "triple" to "3× cropped"
)
internal val colourNames = linkedMapOf(
    "raw" to "Raw",
    "sunlight" to "Sunlight",
    "paper" to "Paper",
    "mono" to "Mono"
)

internal data class DisplayStyle(
    val scaling: String = WatchOptions.DEFAULT_SCALING,
    val colour: String = WatchOptions.DEFAULT_COLOUR,
    val spacing: Int = WatchOptions.DEFAULT_SPACING
) {
    val pixelWidth get() = 100 - spacing
    val summary get() = "${scaleNames.getValue(scaling)} · ${colourNames.getValue(colour)} · $pixelWidth% width"

    fun withPixelWidth(width: Int): DisplayStyle {
        require(width in (100 - WatchOptions.MAX_SPACING)..100)
        return copy(spacing = 100 - width)
    }

    fun writeTo(map: DataMap) {
        map.putString(WatchOptions.SCALING, scaling)
        map.putString(WatchOptions.COLOUR, colour)
        map.putInt(WatchOptions.SPACING, spacing)
    }

    fun encode() = "$scaling/$colour/$spacing"

    companion object {
        fun spacingLimit(options: DataMap) = options.getInt(WatchOptions.SPACING_LIMIT, 20)
            .takeIf { it in 20..WatchOptions.MAX_SPACING } ?: 20

        fun read(map: DataMap) = DisplayStyle(
            map.getString(WatchOptions.SCALING)?.takeIf(WatchOptions::validScaling) ?: WatchOptions.DEFAULT_SCALING,
            map.getString(WatchOptions.COLOUR)?.takeIf(WatchOptions::validColour) ?: WatchOptions.DEFAULT_COLOUR,
            map.getInt(WatchOptions.SPACING, WatchOptions.DEFAULT_SPACING)
                .takeIf(WatchOptions::validSpacing) ?: WatchOptions.DEFAULT_SPACING
        )

        fun decode(value: String?): DisplayStyle? {
            val parts = value?.split('/') ?: return null
            if (parts.size != 3 || !WatchOptions.validScaling(parts[0]) || !WatchOptions.validColour(parts[1])) {
                return null
            }
            val spacing = parts[2].toIntOrNull()?.takeIf(WatchOptions::validSpacing) ?: return null
            return DisplayStyle(parts[0], parts[1], spacing)
        }
    }
}
