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

internal val gridColours = linkedMapOf(
    WatchOptions.DEFAULT_GRID_COLOUR to "Charcoal",
    0xff000000.toInt() to "Black",
    0xff808080.toInt() to "Grey",
    0xffffffff.toInt() to "White",
    0xff1c473f.toInt() to "Forest",
    0xff293b69.toInt() to "Navy"
)

internal fun gridHex(colour: Int) = "#%06X".format(colour and 0xffffff)

internal fun parseGridHex(value: String): Int? {
    val rgb = value.trim().removePrefix("#")
    if (!rgb.matches(Regex("[0-9a-fA-F]{6}"))) return null
    return rgb.toInt(16) or 0xff000000.toInt()
}

internal data class DisplayStyle(
    val scaling: String = WatchOptions.DEFAULT_SCALING,
    val colour: String = WatchOptions.DEFAULT_COLOUR,
    val spacing: Int = WatchOptions.DEFAULT_SPACING,
    val gridColour: Int = WatchOptions.DEFAULT_GRID_COLOUR,
    val gridOpacity: Int = WatchOptions.DEFAULT_GRID_OPACITY
) {
    val customGrid get() = gridColour != WatchOptions.DEFAULT_GRID_COLOUR ||
        gridOpacity != WatchOptions.DEFAULT_GRID_OPACITY
    val gridName get() = gridColours[gridColour] ?: gridHex(gridColour)
    val summary: String get() {
        val grid = if (spacing == 0 || gridOpacity == 0) "Grid off"
            else "$spacing% grid · $gridName · $gridOpacity% opacity"
        return "${scaleNames.getValue(scaling)} · ${colourNames.getValue(colour)} · $grid"
    }

    fun writeTo(map: DataMap, supportsGrid: Boolean) {
        map.putString(WatchOptions.SCALING, scaling)
        map.putString(WatchOptions.COLOUR, colour)
        map.putInt(WatchOptions.SPACING, spacing)
        if (supportsGrid) {
            map.putInt(WatchOptions.GRID_COLOUR, gridColour)
            map.putInt(WatchOptions.GRID_OPACITY, gridOpacity)
        }
    }

    fun encode() = "$scaling/$colour/$spacing" + if (customGrid) "/${gridHex(gridColour)}/$gridOpacity" else ""

    companion object {
        fun supportsGrid(options: DataMap) = options.containsKey(WatchOptions.GRID_COLOUR) &&
            options.containsKey(WatchOptions.GRID_OPACITY)

        fun spacingLimit(options: DataMap) = options.getInt(WatchOptions.SPACING_LIMIT, 20)
            .takeIf { it in 20..WatchOptions.MAX_SPACING } ?: 20

        fun read(map: DataMap): DisplayStyle {
            val grid = map.takeIf(::supportsGrid)
            return DisplayStyle(
                map.getString(WatchOptions.SCALING)?.takeIf(WatchOptions::validScaling) ?: WatchOptions.DEFAULT_SCALING,
                map.getString(WatchOptions.COLOUR)?.takeIf(WatchOptions::validColour) ?: WatchOptions.DEFAULT_COLOUR,
                map.getInt(WatchOptions.SPACING, WatchOptions.DEFAULT_SPACING)
                    .takeIf(WatchOptions::validSpacing) ?: WatchOptions.DEFAULT_SPACING,
                grid?.getInt(WatchOptions.GRID_COLOUR, WatchOptions.DEFAULT_GRID_COLOUR)
                    ?.takeIf(WatchOptions::validGridColour) ?: WatchOptions.DEFAULT_GRID_COLOUR,
                grid?.getInt(WatchOptions.GRID_OPACITY, WatchOptions.DEFAULT_GRID_OPACITY)
                    ?.takeIf(WatchOptions::validGridOpacity) ?: WatchOptions.DEFAULT_GRID_OPACITY
            )
        }

        fun decode(value: String?): DisplayStyle? {
            val parts = value?.split('/') ?: return null
            if ((parts.size != 3 && parts.size != 5) || !WatchOptions.validScaling(parts[0]) || !WatchOptions.validColour(parts[1])) {
                return null
            }
            val spacing = parts[2].toIntOrNull()?.takeIf(WatchOptions::validSpacing) ?: return null
            if (parts.size == 3) return DisplayStyle(parts[0], parts[1], spacing)
            val gridColour = parseGridHex(parts[3]) ?: return null
            val opacity = parts[4].toIntOrNull()?.takeIf(WatchOptions::validGridOpacity) ?: return null
            return DisplayStyle(parts[0], parts[1], spacing, gridColour, opacity)
        }
    }
}
