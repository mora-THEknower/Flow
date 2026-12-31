/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import com.convx.music.ui.screens.navigationBuilder
import com.convx.music.ui.utils.Motion
import com.convx.music.ui.utils.isMorphRoute
import kotlinx.coroutines.launch

private val PrimaryTabRoutes = setOf("home", "radio", "library", "explore", "search_input")

private fun isPrimaryTab(route: String?): Boolean = route != null && route in PrimaryTabRoutes

private fun applePushSpring() = spring<IntOffset>(
    dampingRatio = 0.88f,
    stiffness = 420f,
    visibilityThreshold = IntOffset(1, 1),
)

private fun appleTabFadeIn() = tween<Float>(durationMillis = 220, easing = Motion.PushEasing)
private fun appleTabFadeOut() = tween<Float>(durationMillis = 150, easing = Motion.PushEasing)
private fun appleTabScaleSpring() = spring<Float>(dampingRatio = 0.88f, stiffness = 420f)

/** The app's NavHost: silky Apple-spring push/pop motion plus non-flashing tab transitions. */
@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.animation.ExperimentalSharedTransitionApi::class,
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
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeIn(appleTabFadeIn()) + scaleIn(initialScale = 0.97f, animationSpec = appleTabScaleSpring())
                isMorphRoute(targetState.destination.route) ->
                    slideInHorizontally(Motion.artwork()) { it }
                else ->
                    slideInHorizontally(applePushSpring()) { it }
            }
        },
        exitTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeOut(appleTabFadeOut()) + scaleOut(targetScale = 0.985f, animationSpec = appleTabFadeOut())
                isMorphRoute(targetState.destination.route) ->
                    fadeOut(Motion.artwork(), targetAlpha = 0.7f)
                else ->
                    slideOutHorizontally(applePushSpring()) { Motion.parallaxOffset(it) } +
                        fadeOut(tween(220, easing = Motion.PushEasing), targetAlpha = Motion.PushDimAlpha)
            }
        },
        popEnterTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeIn(appleTabFadeIn()) + scaleIn(initialScale = 0.985f, animationSpec = appleTabScaleSpring())
                isMorphRoute(initialState.destination.route) ->
                    EnterTransition.None
                else ->
                    slideInHorizontally(applePushSpring()) { Motion.parallaxOffset(-it) }
            }
        },
        popExitTransition = {
            when {
                isPrimaryTab(initialState.destination.route) && isPrimaryTab(targetState.destination.route) ->
                    fadeOut(appleTabFadeOut()) + scaleOut(targetScale = 0.97f, animationSpec = appleTabFadeOut())
                isMorphRoute(initialState.destination.route) ->
                    fadeOut(Motion.artwork())
                else ->
                    slideOutHorizontally(applePushSpring()) { it } + fadeOut(tween(200, easing = Motion.PushEasing))
            }
        },
        modifier = Modifier.fillMaxSize(),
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
