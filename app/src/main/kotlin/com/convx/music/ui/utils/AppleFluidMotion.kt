/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.utils

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * WWDC23 (Session 10158) perceptual spring mapping:
 *   k = (2π / τ)²,   ζ = 1 - b   (for b ≥ 0),   ζ = 1 / (1 + b) (for b < 0).
 */
object AppleFluidMotion {
    const val TAB_CROSSFADE_MS = 220
    const val TAB_INITIAL_SCALE = 0.97f
    const val TAB_SCALE_DURATION_SEC = 0.26f

    const val PUSH_DURATION_SEC = 0.32f
    const val PUSH_DIM_ALPHA = 0.88f

    const val UNLOCK_DURATION_SEC = 0.36f
    const val UNLOCK_BOUNCE = 0.14f
    const val UNLOCK_INITIAL_SCALE = 0.93f
    const val UNLOCK_INITIAL_OFFSET_DP = 12f
    const val UNLOCK_STAGGER_MS = 28L
    const val UNLOCK_MAX_STAGGER_INDEX = 5

    /** Tracks active scroll velocity (px/s) so fast flings skip item reveal animations cleanly. */
    @Volatile
    var isFastFling: Boolean = false

    /** Exact WWDC23 conversion from perceptual `(durationSec, bounce)` to `(dampingRatio, stiffness)`. */
    fun durationBounceToSpring(durationSec: Float, bounce: Float = 0f): Pair<Float, Float> {
        val d = if (durationSec.isFinite()) durationSec.coerceIn(0.05f, 4.0f) else 0.4f
        val b = if (bounce.isFinite()) bounce.coerceIn(-0.95f, 0.95f) else 0f
        val omega = (2.0 * PI / d).toFloat()
        val stiffness = omega * omega
        val dampingRatio = if (b >= 0f) {
            (1f - b).coerceIn(0.05f, 1.0f)
        } else {
            (1f / (1f + b)).coerceIn(1.0f, 10.0f)
        }
        return dampingRatio to stiffness
    }

    /** Exact WWDC18 UIScrollView exponential deceleration projection `-v / (1000 * ln(d))`. */
    fun projectDeceleration(velocityPxPerSec: Float, decelerationRate: Float = 0.998f): Float {
        if (!velocityPxPerSec.isFinite()) return 0f
        val rate = if (decelerationRate.isFinite()) decelerationRate.coerceIn(0.80f, 0.9995f).toDouble() else 0.998
        return (-(velocityPxPerSec.toDouble()) / (1000.0 * ln(rate))).toFloat()
    }

    /** Exact WWDC18 progressive edge rubber-banding formula `(o * dim * c) / (dim + c * |o|)`. */
    fun rubberband(overshootPx: Float, dimensionPx: Float, constant: Float = 0.55f): Float {
        if (!overshootPx.isFinite() || !dimensionPx.isFinite() || dimensionPx <= 0f) return 0f
        val sign = if (overshootPx < 0f) -1f else 1f
        val absOver = abs(overshootPx)
        return sign * (absOver * dimensionPx * constant) / (dimensionPx + constant * absOver)
    }

    /** Official SwiftUI `Spring.settlingDuration` in seconds for unit-mass `(dampingRatio, stiffness)`. */
    fun settlingDurationSec(dampingRatio: Float, stiffness: Float, epsilon: Float = 0.001f): Float {
        val zeta = if (dampingRatio.isFinite()) dampingRatio.coerceIn(0.05f, 10f).toDouble() else 1.0
        val k = if (stiffness.isFinite()) stiffness.coerceAtLeast(1f).toDouble() else 300.0
        val eps = if (epsilon.isFinite()) epsilon.coerceIn(1e-5f, 0.1f).toDouble() else 0.001
        val w0 = sqrt(k)
        val negLnEps = -ln(eps)
        val t = if (zeta <= 1.0) {
            negLnEps / (zeta * w0)
        } else {
            negLnEps / (w0 * (zeta - sqrt(zeta * zeta - 1.0)))
        }
        return t.toFloat()
    }

    /** Maps Apple's perceptual (durationSec, bounce) pair to a Compose [SpringSpec]. */
    fun <T> perceptualSpring(
        durationSec: Float,
        bounce: Float = 0f,
        visibilityThreshold: T? = null,
    ): SpringSpec<T> {
        val (dampingRatio, stiffness) = durationBounceToSpring(durationSec, bounce)
        return spring(
            dampingRatio = dampingRatio,
            stiffness = stiffness,
            visibilityThreshold = visibilityThreshold,
        )
    }

    /** Zero-bounce critically damped spring for button/tap-triggered closes and opens. */
    fun <T> tapCloseSpring(durationSec: Float = 0.30f): SpringSpec<T> =
        perceptualSpring(durationSec = durationSec, bounce = 0f)

    /** Subtle underdamped spring reserved for velocity-carrying momentum flick releases. */
    fun <T> flickReleaseSpring(durationSec: Float = 0.34f, bounce: Float = 0.14f): SpringSpec<T> =
        perceptualSpring(durationSec = durationSec, bounce = bounce)

    /** Sheet spring tuned for full-width edge-attached player and modal sheets. */
    fun <T> sheetSpring(durationSec: Float = 0.34f, bounce: Float = 0.06f): SpringSpec<T> =
        perceptualSpring(durationSec = durationSec, bounce = bounce)

    /** Crisp detent snap spring for segmented controls, pills, and tab pucks. */
    fun <T> detentSnapSpring(durationSec: Float = 0.26f): SpringSpec<T> =
        perceptualSpring(durationSec = durationSec, bounce = 0.08f)

    /** Critically damped UINavigationController push/pop spring (zero overshoot). */
    fun pushSpring(): SpringSpec<IntOffset> = perceptualSpring(
        durationSec = PUSH_DURATION_SEC,
        bounce = 0f,
        visibilityThreshold = IntOffset(1, 1),
    )

    /** Predictive-back-safe tween matching the perceptual pace of [pushSpring]. */
    fun pushPopTween(): androidx.compose.animation.core.TweenSpec<IntOffset> =
        androidx.compose.animation.core.tween(
            durationMillis = (PUSH_DURATION_SEC * 1000f).toInt().coerceIn(220, 380),
            easing = androidx.compose.animation.core.FastOutSlowInEasing,
        )

    /** Smooth zoom-in spring for primary tab switches. */
    fun tabScaleSpring(): SpringSpec<Float> = perceptualSpring(
        durationSec = TAB_SCALE_DURATION_SEC,
        bounce = 0f,
    )

    /** Subtle underdamped spring for iOS Home Screen unlock zoom-in cards. */
    fun unlockSpring(): SpringSpec<Float> = perceptualSpring(
        durationSec = UNLOCK_DURATION_SEC,
        bounce = UNLOCK_BOUNCE,
    )

    /** Spatial stagger delay in milliseconds, capped at the first 8 items. */
    fun staggerDelayMs(index: Int): Long =
        index.coerceIn(0, UNLOCK_MAX_STAGGER_INDEX) * UNLOCK_STAGGER_MS
}

/** Per-screen auto-incrementing index source so grouped Settings cards cascade sequentially. */
class UnlockCascadeScope(val scopeKey: String) {
    private var cursor = 0
    fun nextIndex(): Int = cursor++
    fun reset() { cursor = 0 }
}

val LocalUnlockCascade = compositionLocalOf<UnlockCascadeScope?> { null }

@Composable
fun ProvideUnlockCascade(scopeKey: String = "default", content: @Composable () -> Unit) {
    val scope = remember(scopeKey) { UnlockCascadeScope(scopeKey) }
    scope.reset()
    CompositionLocalProvider(LocalUnlockCascade provides scope, content = content)
}

/**
 * Zero-allocation `Modifier.Node` implementation of the iOS Home Screen unlock zoom-in cascade.
 * Replaces `Modifier.composed` to eliminate per-item subcomposition and protect 1% frame lows
 * across 60 / 90 / 120 / 144 Hz displays.
 */
fun Modifier.appleUnlockEntrance(
    index: Int,
    enabled: Boolean = true,
    scopeKey: String = "screen",
): Modifier = if (!enabled) this else this then RevealElement(
    initialScale = AppleFluidMotion.UNLOCK_INITIAL_SCALE,
    offsetDp = AppleFluidMotion.UNLOCK_INITIAL_OFFSET_DP,
    durationSec = AppleFluidMotion.UNLOCK_DURATION_SEC,
    bounce = AppleFluidMotion.UNLOCK_BOUNCE,
    delayMs = AppleFluidMotion.staggerDelayMs(index),
    oneShotKey = "$scopeKey#$index",
)

/**
 * Zero-allocation `Modifier.Node` scroll-reveal for cards, albums, and headings entering the
 * viewport. Runs strictly via `placeWithLayer` (draw phase, zero recomposition per frame).
 */
fun Modifier.appleScrollReveal(
    initialScale: Float = 0.94f,
    offsetDp: Float = 16f,
    durationSec: Float = 0.36f,
    bounce: Float = 0.12f,
): Modifier = this then RevealElement(
    initialScale = initialScale,
    offsetDp = offsetDp,
    horizontal = false,
    durationSec = durationSec,
    bounce = bounce,
    delayMs = 0L,
    oneShotKey = null,
)

/**
 * Zero-allocation `Modifier.Node` horizontal reveal for cards entering left/right carousels.
 */
fun Modifier.appleHorizontalReveal(
    initialScale: Float = 0.95f,
    offsetDp: Float = 18f,
    durationSec: Float = 0.34f,
    bounce: Float = 0.10f,
): Modifier = this then RevealElement(
    initialScale = initialScale,
    offsetDp = offsetDp,
    horizontal = true,
    durationSec = durationSec,
    bounce = bounce,
    delayMs = 0L,
    oneShotKey = null,
)

private data class RevealElement(
    val initialScale: Float,
    val offsetDp: Float,
    val horizontal: Boolean = false,
    val durationSec: Float,
    val bounce: Float,
    val delayMs: Long,
    val oneShotKey: String?,
) : ModifierNodeElement<RevealNode>() {
    override fun create(): RevealNode = RevealNode(
        initialScale = initialScale,
        offsetDp = offsetDp,
        horizontal = horizontal,
        durationSec = durationSec,
        bounce = bounce,
        delayMs = delayMs,
        oneShotKey = oneShotKey,
    )

    override fun update(node: RevealNode) {
        node.initialScale = initialScale
        node.offsetDp = offsetDp
        node.horizontal = horizontal
        node.durationSec = durationSec
        node.bounce = bounce
        node.delayMs = delayMs
        node.oneShotKey = oneShotKey
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "appleReveal"
        properties["initialScale"] = initialScale
        properties["offsetDp"] = offsetDp
        properties["horizontal"] = horizontal
        properties["durationSec"] = durationSec
        properties["bounce"] = bounce
        properties["delayMs"] = delayMs
    }
}

private class RevealNode(
    var initialScale: Float,
    var offsetDp: Float,
    var horizontal: Boolean,
    var durationSec: Float,
    var bounce: Float,
    var delayMs: Long,
    var oneShotKey: String?,
) : LayoutModifierNode, Modifier.Node() {

    private val progress = Animatable(1f)
    private var job: Job? = null

    override fun onAttach() {
        val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
        if (!animatorsEnabled || AppleFluidMotion.isFastFling) {
            job = coroutineScope.launch { progress.snapTo(1f) }
            return
        }
        job = coroutineScope.launch {
            progress.snapTo(0f)
            if (delayMs > 0L) delay(delayMs)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = AppleFluidMotion.perceptualSpring(
                    durationSec = durationSec,
                    bounce = bounce,
                ),
            )
        }
    }

    override fun onDetach() {
        job?.cancel()
        job = null
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val p = progress.value
            if (p >= 0.999f) {
                // Fast path: settled items emit zero extra GPU RenderNode layer.
                placeable.placeRelative(0, 0)
            } else {
                val s = initialScale + (1f - initialScale) * p
                val delta = (1f - p) * offsetDp * density
                val a = (p * 1.4f).coerceIn(0f, 1f)
                placeable.placeRelativeWithLayer(0, 0) {
                    scaleX = s
                    scaleY = s
                    if (horizontal) translationX = delta else translationY = delta
                    alpha = a
                }
            }
        }
    }
}
