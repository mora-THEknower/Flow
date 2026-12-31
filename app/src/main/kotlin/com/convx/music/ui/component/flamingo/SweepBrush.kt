package com.convx.music.ui.component.flamingo

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor

private val SolidFocusedWhite = SolidColor(Color(0xFFFFFFFF))
private val SolidUnfocusedWhite = SolidColor(Color(0x2EFFFFFF))

/**
 * Brush for one character of the line being sung. [percent] is how far the sweep has
 * travelled over the character and [spread] is half the width of its soft edge.
 * Reuses cached solid brushes when a word is outside the active wipe band to avoid
 * per-frame allocations at 60–120 Hz.
 */
internal fun sweepBrush(percent: Float, spread: Float, sung: Color, unsung: Color): Brush {
    if (percent >= 1f + spread) return if (sung == SolidFocusedWhite.value) SolidFocusedWhite else SolidColor(sung)
    if (percent <= -spread) return if (unsung == SolidUnfocusedWhite.value) SolidUnfocusedWhite else SolidColor(unsung)
    val startStop = (percent - spread).coerceIn(0f, 1f)
    val endStop = (percent + spread).coerceIn(startStop, 1f)
    return Brush.horizontalGradient(
        colorStops = arrayOf(
            0f to sung,
            startStop to sung,
            endStop to unsung,
        ),
    )
}
