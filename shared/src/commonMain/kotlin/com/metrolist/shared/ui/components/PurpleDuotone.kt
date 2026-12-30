package com.metrolist.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import com.metrolist.shared.settings.Settings

/**
 * Monochrome purple duotone: input luminance maps from deep violet shadows (0.10, 0.0, 0.26)
 * to pale lavender highlights via a (0.62, 0.34, 1.15) ramp.
 */
val PurpleDuotoneColorMatrix: ColorMatrix =
    ColorMatrix().apply {
        val shadow = floatArrayOf(0.10f, 0.0f, 0.26f)
        val scale = floatArrayOf(0.62f, 0.34f, 1.15f)
        val rowMajor = this.values
        for (channel in 0 until 3) {
            rowMajor[channel * 5] = scale[channel] * 0.299f
            rowMajor[channel * 5 + 1] = scale[channel] * 0.587f
            rowMajor[channel * 5 + 2] = scale[channel] * 0.114f
            rowMajor[channel * 5 + 3] = 0f
            rowMajor[channel * 5 + 4] = shadow[channel] * 255f
        }
        rowMajor[15] = 0f
        rowMajor[16] = 0f
        rowMajor[17] = 0f
        rowMajor[18] = 1f
        rowMajor[19] = 0f
    }

val PurpleDuotoneFilter: ColorFilter = ColorFilter.colorMatrix(PurpleDuotoneColorMatrix)

/** Returns the duotone filter while chopped & screwed mode is active; reads settings in composition. */
@Composable
fun purpleDuotoneFilterIfChopped(): ColorFilter? = if (Settings.shared.playbackEffectConfig.isChoppedScrewed) PurpleDuotoneFilter else null
