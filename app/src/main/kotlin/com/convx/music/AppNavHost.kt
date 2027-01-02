/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import com.convx.music.ui.ios.compat.AppTheme
import com.convx.music.ui.screens.navigationBuilder
import com.convx.music.ui.utils.AppleFluidMotion
import com.convx.music.ui.utils.Motion
import com.convx.music.ui.utils.isMorphRoute

private val PrimaryTabRoutes = setOf("home", "radio", "library", "explore", "search_input")

private fun isPrimaryTab(route: String?): Boolean = route != null && route in PrimaryTabRoutes

/** The app's NavHost: opaque non-flashing tab cross-dissolves + critically damped iOS push/pop. */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
fun AppNavHost(
    navController: NavHostController,
    startDestination: String,
    scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
    activity: android.app.Activity,
    snackbarHostState: SnackbarHostState,
    accountImageUrl: String?,
    accountName: String,
    onAccountClick: () -> Unit,
) {
    val tabMs = AppleFluidMotion.TAB_CROSSFADE_MS
    val pushSpring = AppleFluidMotion.pushSpring()
    val popTween = AppleFluidMotion.pushPopTween()
    val tabScaleSpring = AppleFluidMotion.tabScaleSpring()

    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeIn(tween(tabMs, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = AppleFluidMotion.TAB_INITIAL_SCALE, animationSpec = tabScaleSpring)
                isMorphRoute(targetState.destination.route) ->
                    slideInHorizontally(Motion.artwork()) { it }
                else ->
                    slideInHorizontally(pushSpring) { it }
            }
        },
        exitTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    // Equal duration without shrinking prevents a bright/dark flash gap between tabs.
                    fadeOut(tween(tabMs, easing = LinearEasing))
                isMorphRoute(targetState.destination.route) ->
                    fadeOut(Motion.artwork(), targetAlpha = 0.7f)
                else ->
                    // Pure hardware translationX: avoids allocating a full-screen offscreen alpha
                    // buffer for Home (hundreds of cards/artworks) during Home <-> Settings slides.
                    slideOutHorizontally(pushSpring) { Motion.parallaxOffset(it) }
            }
        },
        popEnterTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeIn(tween(tabMs, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = AppleFluidMotion.TAB_INITIAL_SCALE, animationSpec = tabScaleSpring)
                isMorphRoute(initialState.destination.route) ->
                    EnterTransition.None
                else ->
                    slideInHorizontally(popTween) { Motion.parallaxOffset(-it) }
            }
        },
        popExitTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeOut(tween(tabMs, easing = LinearEasing))
                isMorphRoute(initialState.destination.route) ->
                    fadeOut(Motion.artwork())
                else ->
                    slideOutHorizontally(popTween) { it }
            }
        },
        // Override DefaultNavTransitions' scaleOut(0.7f) shrinking card on ALL pages:
        // edge back gestures now match the back button's 1:1 horizontal parallax slide.
        predictivePopEnterTransition = { _ ->
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeIn(tween(tabMs, easing = FastOutSlowInEasing))
                isMorphRoute(initialState.destination.route) ->
                    EnterTransition.None
                else ->
                    slideInHorizontally(popTween) { Motion.parallaxOffset(-it) }
            }
        },
        predictivePopExitTransition = { _ ->
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeOut(tween(tabMs, easing = LinearEasing))
                isMorphRoute(initialState.destination.route) ->
                    fadeOut(Motion.artwork())
                else ->
                    slideOutHorizontally(popTween) { it }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(AppTheme.colorScheme.background),
    ) {
        navigationBuilder(
            navController = navController,
            scrollBehavior = scrollBehavior,
            activity = activity,
            snackbarHostState = snackbarHostState,
            accountImageUrl = accountImageUrl,
            accountName = accountName,
            onAccountClick = onAccountClick,
        )
    }
}
