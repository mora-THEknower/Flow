/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Flow 7.7 word-by-word lyrics renderers (Apple Music, Spicy Lyrics without aura bg, Karaoke)
 * engineered for zero per-frame recomposition and locked 60/90/120 Hz rendering.
 */

package com.convx.music.ui.player.lyrics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.convx.music.lyrics.FlowLyricsNative
import com.convx.music.lyrics.LyricsEntry
import com.convx.music.lyrics.WordTimestamp
import com.convx.music.lyrics.wordsWithSpacing
import com.convx.music.ui.component.followLyricLine
import com.convx.music.ui.component.lyricRubber
import com.convx.music.ui.component.rememberLyricRubber
import com.convx.music.ui.utils.AppleFluidMotion
import com.convx.music.ui.utils.DisplayFramePacing
import kotlinx.coroutines.delay
import kotlin.math.abs

private fun isRtlLine(text: String): Boolean {
    for (ch in text) {
        val code = ch.code
        if (code in 0x0591..0x08FF || code in 0xFB1D..0xFDFF || code in 0xFE70..0xFEFC) {
            return true
        }
        if (code in 0x0041..0x007A || code in 0x00C0..0x024F) {
            return false
        }
    }
    return false
}

enum class Flow7LyricsMode {
    APPLE_MUSIC,
    SPICY,
    KARAOKE,
}

/**
 * High-performance word-by-word Flow 7 lyrics renderer:
 * - [Flow7LyricsMode.APPLE_MUSIC]: critically damped focus + crisp perceptual depth fade
 * - [Flow7LyricsMode.SPICY]: energetic spring pop + lifted word glow (NO aura bg)
 * - [Flow7LyricsMode.KARAOKE]: bold high-contrast syllable sweep with smooth auto-scroll
 *
 * Performance architecture:
 * - All per-frame word progress (`alpha`, Spicy `scale`/`translationY`) is read EXCLUSIVELY
 *   inside `Modifier.graphicsLayer { ... }` (Layer phase -> ZERO recomposition per frame!).
 * - Zero per-line `Modifier.blur` passes inside the full-screen gradient mask (eliminates GPU stalls).
 * - Paced frame clock pauses automatically when playback is paused.
 * - Uses zero-copy `DirectByteBuffer` shared memory (`LyricsFrameClock`) for active-line lookup
 *   and word physics math.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Flow7LyricsView(
    mode: Flow7LyricsMode,
    lines: List<LyricsEntry>,
    positionMs: () -> Long,
    isPlaying: Boolean = true,
    fontFamily: FontFamily = FontFamily.Default,
    fontSize: Float = 30f,
    lineSpacing: Float = 1.32f,
    textColor: Color = Color.White,
    textAlign: TextAlign = TextAlign.Start,
    showTranslation: Boolean = false,
    @Suppress("UNUSED_PARAMETER") useBlur: Boolean = true,
    glowEnabled: Boolean = true,
    isSynced: Boolean = true,
    autoScrollEnabled: Boolean = true,
    onSeek: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val rubber = rememberLyricRubber(listState)
    val playheadProvider by rememberUpdatedState(positionMs)

    val frameClock = remember(lines) { FlowLyricsNative.LyricsFrameClock(lines) }
    val playheadMsState = remember { mutableLongStateOf(positionMs()) }
    var activeIndex by remember(lines, isSynced) {
        mutableIntStateOf(if (isSynced) frameClock.stepLine(positionMs()) else -1)
    }

    // Single paced frame clock (~60 Hz max); pauses completely when not playing.
    LaunchedEffect(lines, isSynced, isPlaying) {
        if (!isSynced || lines.isEmpty()) return@LaunchedEffect
        val nowPos = playheadProvider()
        playheadMsState.longValue = nowPos
        activeIndex = frameClock.stepLine(nowPos)
        if (!isPlaying) return@LaunchedEffect

        var lastTickNs = 0L
        while (true) {
            withFrameNanos { now ->
                if (now - lastTickNs >= DisplayFramePacing.LYRICS_MIN_INTERVAL_NS) {
                    lastTickNs = now
                    val pos = playheadProvider()
                    playheadMsState.longValue = pos
                    val next = frameClock.stepLine(pos)
                    if (next != activeIndex) {
                        activeIndex = next
                    }
                }
            }
        }
    }

    // Smooth auto-scroll that yields cleanly to user drags.
    var userPausedScroll by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userPausedScroll++
        }
    }
    LaunchedEffect(userPausedScroll) {
        if (userPausedScroll == 0) return@LaunchedEffect
        delay(2_800L)
        userPausedScroll = 0
    }
    LaunchedEffect(activeIndex, autoScrollEnabled, isSynced, userPausedScroll) {
        if (autoScrollEnabled && isSynced && userPausedScroll == 0 && activeIndex >= 0) {
            listState.followLyricLine(activeIndex, animate = true, rubber = rubber)
        }
    }

    val horizontalAlign = when (textAlign) {
        TextAlign.Center -> Alignment.CenterHorizontally
        TextAlign.End -> Alignment.End
        else -> Alignment.Start
    }
    val pivotX = when (textAlign) {
        TextAlign.Center -> 0.5f
        TextAlign.End -> 1f
        else -> 0f
    }
    val itemArrangement = when (textAlign) {
        TextAlign.Center -> Arrangement.Center
        TextAlign.End -> Arrangement.End
        else -> Arrangement.Start
    }
    val modeId = when (mode) {
        Flow7LyricsMode.SPICY -> 1
        Flow7LyricsMode.KARAOKE -> 2
        Flow7LyricsMode.APPLE_MUSIC -> 0
    }

    // Cached styles & shadows: zero allocations during playback or scrolling.
    val baseStyle = remember(fontFamily, fontSize, lineSpacing, textColor, textAlign) {
        TextStyle(
            fontFamily = fontFamily,
            fontSize = fontSize.sp,
            lineHeight = (fontSize * lineSpacing).sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.015f * fontSize).sp,
            color = textColor,
            textAlign = textAlign,
        )
    }
    // Zero-blur crisp highlight style: avoids Skia Gaussian shadow blur masks per glyph per frame.
    val activeWordStyle = baseStyle
    val translationStyle = remember(fontFamily, fontSize, textColor, textAlign) {
        TextStyle(
            fontFamily = fontFamily,
            fontSize = (fontSize * 0.56f).sp,
            lineHeight = (fontSize * 0.70f).sp,
            fontWeight = FontWeight.Medium,
            color = textColor.copy(alpha = 0.68f),
            textAlign = textAlign,
        )
    }
    val springSpec = remember(mode) {
        when (mode) {
            Flow7LyricsMode.SPICY -> AppleFluidMotion.perceptualSpring<Float>(0.42f, bounce = 0.16f)
            Flow7LyricsMode.KARAOKE -> AppleFluidMotion.perceptualSpring<Float>(0.36f, bounce = 0.08f)
            Flow7LyricsMode.APPLE_MUSIC -> AppleFluidMotion.perceptualSpring<Float>(0.46f, bounce = 0.0f)
        }
    }
    val fadeSpec = remember { AppleFluidMotion.perceptualSpring<Float>(0.32f, bounce = 0f) }

    // Precompute fallback word lists once per song so every line renders word-by-word cleanly.
    val synthesizedFallbackWords = remember(lines) {
        lines.mapIndexed { idx, entry ->
            val existing = entry.wordsWithSpacing()
            if (existing.isNotEmpty() || entry.text.isBlank()) {
                existing
            } else {
                val tokens = entry.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (tokens.isEmpty()) {
                    emptyList()
                } else {
                    val startMs = entry.time
                    val nextMs = lines.getOrNull(idx + 1)?.time?.takeIf { it > startMs } ?: (startMs + 2_600L)
                    val spanSec = ((nextMs - startMs).coerceIn(600L, 6_000L)) / 1000.0
                    val step = spanSec / tokens.size
                    val baseSec = startMs / 1000.0
                    tokens.mapIndexed { wIdx, word ->
                        WordTimestamp(
                            text = if (wIdx < tokens.lastIndex) "$word " else word,
                            startTime = baseSec + wIdx * step,
                            endTime = baseSec + (wIdx + 1) * step,
                        )
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val verticalPad = (maxHeight * 0.36f).coerceAtLeast(120.dp)
        val density = LocalDensity.current
        val spicyLiftPx = with(density) { 2.dp.toPx() }
        val fadeBrush = remember {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.12f to Color.Black,
                0.84f to Color.Black,
                1f to Color.Transparent,
            )
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 24.dp,
                end = 24.dp,
                top = verticalPad,
                bottom = verticalPad + 80.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(
                when (mode) {
                    Flow7LyricsMode.SPICY -> 24.dp
                    Flow7LyricsMode.KARAOKE -> 20.dp
                    Flow7LyricsMode.APPLE_MUSIC -> 22.dp
                },
            ),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
                },
        ) {
            itemsIndexed(
                items = lines,
                key = { idx, item -> "${idx}_${item.time}" },
                contentType = { _, _ -> "flow7_lyric_line" },
            ) { index, entry ->
                val isActive = isSynced && index == activeIndex
                val distance = if (isSynced && activeIndex >= 0) abs(index - activeIndex) else 0
                val isRtl = remember(entry.text) { isRtlLine(entry.text) }
                val lineDirection = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                val lineTextDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr
                val isRightSide = entry.agent == "v2"
                val lineAlign = when {
                    isRightSide && isRtl -> Alignment.Start
                    isRightSide -> Alignment.End
                    textAlign == TextAlign.Center -> Alignment.CenterHorizontally
                    isRtl && textAlign == TextAlign.Start -> Alignment.End
                    else -> horizontalAlign
                }
                val linePivotX = when (lineAlign) {
                    Alignment.CenterHorizontally -> 0.5f
                    Alignment.End -> 1f
                    else -> 0f
                }
                val lineTextAlign = when {
                    isRightSide && isRtl -> TextAlign.Left
                    isRightSide -> TextAlign.Right
                    textAlign == TextAlign.Center -> TextAlign.Center
                    isRtl -> TextAlign.Right
                    textAlign == TextAlign.End -> TextAlign.Right
                    else -> TextAlign.Left
                }
                val lineArrangement = when (lineAlign) {
                    Alignment.CenterHorizontally -> Arrangement.Center
                    Alignment.End -> if (isRtl) Arrangement.Start else Arrangement.End
                    else -> if (isRtl) Arrangement.End else Arrangement.Start
                }

                val targetAlpha = when {
                    !isSynced -> 0.92f
                    isActive -> 1.0f
                    distance == 1 -> if (mode == Flow7LyricsMode.KARAOKE) 0.44f else 0.36f
                    distance == 2 -> 0.22f
                    else -> 0.14f
                }
                val targetScale = when {
                    !isSynced -> 1.0f
                    isActive -> when (mode) {
                        Flow7LyricsMode.SPICY -> 1.05f
                        Flow7LyricsMode.KARAOKE -> 1.03f
                        Flow7LyricsMode.APPLE_MUSIC -> 1.02f
                    }
                    distance == 1 -> 0.985f
                    else -> 0.955f
                }
                val animAlpha by animateFloatAsState(
                    targetValue = targetAlpha,
                    animationSpec = fadeSpec,
                    label = "f7_alpha",
                )
                val animScale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = springSpec,
                    label = "f7_scale",
                )

                val words = synthesizedFallbackWords.getOrNull(index).orEmpty()
                val translation by entry.translatedTextFlow.collectAsStateWithLifecycle()
                val interactionSource = remember { MutableInteractionSource() }
                val lineStyle = remember(baseStyle, lineTextAlign, lineTextDirection, entry.isBackground) {
                    baseStyle.copy(
                        textAlign = lineTextAlign,
                        textDirection = lineTextDirection,
                        fontSize = if (entry.isBackground) (fontSize * 0.80f).sp else baseStyle.fontSize,
                    )
                }
                val wordStyle = remember(activeWordStyle, lineTextAlign, lineTextDirection, entry.isBackground) {
                    activeWordStyle.copy(
                        textAlign = lineTextAlign,
                        textDirection = lineTextDirection,
                        fontSize = if (entry.isBackground) (fontSize * 0.80f).sp else activeWordStyle.fontSize,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .lyricRubber(rubber, index)
                        .graphicsLayer {
                            scaleX = animScale
                            scaleY = animScale
                            alpha = animAlpha
                            transformOrigin = TransformOrigin(linePivotX, 0.5f)
                            if (mode == Flow7LyricsMode.SPICY && isActive) {
                                translationY = -spicyLiftPx
                            }
                        }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                        ) {
                            if (isSynced) {
                                onSeek(entry.time.toInt())
                                userPausedScroll = 0
                            }
                        }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = lineAlign,
                ) {
                    if (isActive && words.isNotEmpty()) {
                        // Wrap word-by-word FlowRow in line's native direction so Arabic sweeps
                        // right-to-left and English sweeps left-to-right regardless of app LTR shell.
                        CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
                            FlowRow(
                                horizontalArrangement = lineArrangement,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                words.forEach { w ->
                                    val wStartMs = remember(w) { (w.startTime * 1000.0).toLong() }
                                    val wEndMs = remember(w) { (w.endTime * 1000.0).toLong() }
                                    Text(
                                        text = w.text,
                                        style = wordStyle,
                                        modifier = Modifier.graphicsLayer {
                                            frameClock.stepWord(
                                                playheadMs = playheadMsState.longValue,
                                                wordStartMs = wStartMs,
                                                wordEndMs = wEndMs,
                                                modeId = modeId,
                                            )
                                            alpha = frameClock.wordAlpha
                                            if (modeId == 1) {
                                                scaleX = frameClock.wordScale
                                                scaleY = frameClock.wordScale
                                                translationY = frameClock.wordOffsetY
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = entry.text,
                            style = lineStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (showTranslation && !translation.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = translation.orEmpty(),
                            style = remember(translationStyle, lineTextAlign) {
                                if (translationStyle.textAlign == lineTextAlign) translationStyle else translationStyle.copy(textAlign = lineTextAlign)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { alpha = if (isActive) 1f else 0.62f },
                        )
                    }
                }
            }
        }
    }
}
