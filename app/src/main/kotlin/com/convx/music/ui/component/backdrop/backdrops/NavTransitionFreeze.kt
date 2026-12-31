/*
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.convx.music.ui.component.backdrop.backdrops

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.convx.music.ui.utils.lastNavWasPop
import kotlinx.coroutines.flow.collectLatest

// Covers the 360ms critically damped push/pop plus frame-delivery jitter; avoids mid-flight blur snaps.
private const val PushTransitionFreezeWindowNs = 400_000_000L
private const val TabTransitionFreezeWindowNs = 260_000_000L

private val PrimaryTabRoutes = setOf("home", "radio", "library", "explore", "search_input")

/** Freezes the app backdrop for a navigation transition, which does not trigger [BackdropFreeze]'s scroll-based freeze. */
class NavTransitionFreeze {
    private val startedAtNs = longArrayOf(0L)
    private val windowNs = longArrayOf(PushTransitionFreezeWindowNs)

    val frozen: () -> Boolean = {
        val started = startedAtNs[0]
        started != 0L && System.nanoTime() - started < windowNs[0]
    }

    fun markTransitionStarted(isTabSwitch: Boolean = false) {
        windowNs[0] = if (isTabSwitch) TabTransitionFreezeWindowNs else PushTransitionFreezeWindowNs
        startedAtNs[0] = System.nanoTime()
    }
}

/** Freezes route pushes and tab cross-dissolves to matched durations so glass chrome settles cleanly. */
@Composable
fun rememberNavTransitionFreeze(currentRoute: String?): NavTransitionFreeze {
    val freeze = remember { NavTransitionFreeze() }
    val previousRoute = remember { arrayOf<String?>(null) }
    LaunchedEffect(currentRoute) {
        val prev = previousRoute[0]
        previousRoute[0] = currentRoute
        if (!lastNavWasPop()) {
            val isTabSwitch = prev != null && prev in PrimaryTabRoutes && currentRoute != null && currentRoute in PrimaryTabRoutes
            freeze.markTransitionStarted(isTabSwitch = isTabSwitch)
        }
    }
    return freeze
}

/**
 * Freezes backdrop recording while a pager changes tabs. Observe scroll state
 * in a coroutine so the draw-phase freeze check does not trigger invalidations.
 */
@Composable
fun rememberPagerTransitionFreeze(pagerState: PagerState): NavTransitionFreeze {
    val freeze = remember { NavTransitionFreeze() }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress }
            .collectLatest { scrolling ->
                while (scrolling) {
                    freeze.markTransitionStarted()
                    withFrameNanos { }
                }
            }
    }
    return freeze
}
