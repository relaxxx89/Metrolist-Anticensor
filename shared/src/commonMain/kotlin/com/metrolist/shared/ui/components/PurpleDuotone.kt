package com.metrolist.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import com.metrolist.shared.settings.Settings

/** Duotone shadow offsets per red, green and blue channel, normalized to 0..1. */
internal val PurpleDuotoneShadow = floatArrayOf(0.10f, 0.0f, 0.26f)

/** Duotone highlight ramp applied to luminance per channel. */
internal val PurpleDuotoneScale = floatArrayOf(0.62f, 0.34f, 1.15f)

/** Rec.601 luma weights shared by the Compose and Core Image matrices. */
internal val PurpleDuotoneLuma = floatArrayOf(0.299f, 0.587f, 0.114f)

/**
 * Monochrome purple duotone: input luminance maps from deep violet shadows (0.10, 0.0, 0.26)
 * to pale lavender highlights via a (0.62, 0.34, 1.15) ramp.
 */
val PurpleDuotoneColorMatrix: ColorMatrix =
    ColorMatrix().apply {
        val shadow = PurpleDuotoneShadow
        val scale = PurpleDuotoneScale
        val luma = PurpleDuotoneLuma
        val rowMajor = this.values
        for (channel in 0 until 3) {
            rowMajor[channel * 5] = scale[channel] * luma[0]
            rowMajor[channel * 5 + 1] = scale[channel] * luma[1]
            rowMajor[channel * 5 + 2] = scale[channel] * luma[2]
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

/** Returns true while chopped & screwed mode and its purple grade are both enabled; reads settings in composition. */
@Composable
fun isPurpleGradeActive(): Boolean = Settings.shared.playbackEffectConfig.isChoppedScrewed && Settings.shared.purpleGradeEnabled

/** Returns the duotone filter while chopped & screwed mode and its purple grade are enabled; reads settings in composition. */
@Composable
fun purpleDuotoneFilterIfChopped(): ColorFilter? = if (isPurpleGradeActive()) PurpleDuotoneFilter else null
