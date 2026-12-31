/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.utils

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Auto-detects the device's highest native refresh rate (60 / 90 / 120 / 144 / 165 Hz),
 * requests it on the active [Window] for crisp 1% lows, and exposes adaptive frame-pacing
 * intervals so background loops (lyrics wipe, glow) don't burn double GPU work at 120+ Hz.
 */
object DisplayFramePacing {
    private val mutableMaxHz = MutableStateFlow(60f)
    val maxRefreshRateHz: StateFlow<Float> = mutableMaxHz.asStateFlow()

    /** Minimum frame interval for heavy lyrics/glow draw loops (~60 Hz cap saves 50% GPU on 120 Hz). */
    const val LYRICS_MIN_INTERVAL_NS: Long = 16_000_000L

    /** Active frame budget in nanoseconds for the detected display refresh rate. */
    val frameBudgetNs: Long
        get() = (1_000_000_000.0 / mutableMaxHz.value.coerceAtLeast(60f)).toLong()

    /** Queries the highest mode at the current resolution and requests it without downgrading resolution. */
    fun applyHighestRefreshRate(activity: Activity) {
        val window = activity.window ?: return
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager?.defaultDisplay
        } ?: return

        val modes = display.supportedModes ?: return
        if (modes.isEmpty()) return

        val current = display.mode
        // Prefer the highest refresh rate matching the active physical resolution.
        val sameResModes = modes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        val bestMode = (sameResModes.ifEmpty { modes.toList() })
            .maxByOrNull { it.refreshRate } ?: return

        val maxHz = bestMode.refreshRate.coerceAtLeast(60f)
        mutableMaxHz.value = maxHz
        applyPreferredMode(window, bestMode)
    }

    private fun applyPreferredMode(window: Window, bestMode: Display.Mode) {
        val lp = window.attributes
        if (lp.preferredDisplayModeId != bestMode.modeId) {
            lp.preferredDisplayModeId = bestMode.modeId
            lp.preferredRefreshRate = bestMode.refreshRate
            window.attributes = lp
        }
    }

    fun formatHzLabel(): String = "${mutableMaxHz.value.roundToInt()} Hz"
}
