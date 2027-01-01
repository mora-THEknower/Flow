/**
 * Flow Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.screens.settings

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.convx.music.R
import com.convx.music.ai.LyraModelManager
import com.convx.music.ui.component.IosSettingsGroup
import com.convx.music.ui.component.IosSettingsItem
import com.convx.music.ui.ios.compat.CircularProgressIndicator
import com.convx.music.ui.ios.compat.Icon
import com.convx.music.ui.ios.compat.Text
import com.convx.music.ui.ios.foundation.IosTheme
import kotlinx.coroutines.launch

/**
 * Unified Lyra AI hub matching Flow 8.0's iOS grouped design system.
 * Intentionally omits any cursive OLED intro per user request while keeping a
 * subtle animated star emblem beside the header.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyraAiSettingsScreen(
    navController: NavController,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val pulse = rememberInfiniteTransition(label = "lyra_star_pulse")
    val starScale by pulse.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "lyra_star_scale",
    )
    val starRotation by pulse.animateFloat(
        initialValue = -6f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "lyra_star_rot",
    )

    SettingsPage(
        navController = navController,
        title = "Lyra AI",
        horizontalPadding = 16.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF7C4DFF), Color(0xFFFF3D71)),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.sparks),
                    contentDescription = "Lyra AI",
                    tint = Color.White,
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer {
                            scaleX = starScale
                            scaleY = starScale
                            rotationZ = starRotation
                        },
                )
            }
            Text(
                text = "On-device audio models, smart DJ analysis & lyrics tools",
                style = IosTheme.typography.footnote,
                color = IosTheme.colors.secondaryLabel,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(12.dp))

        IosSettingsGroup(
            title = "On-Device Models (Lyra AI Packs)",
            items = LyraModelManager.Pack.entries.map { pack ->
                val state by remember(pack) {
                    LyraModelManager.observe(context, pack)
                }.collectAsStateWithLifecycle()

                IosSettingsItem(
                    icon = painterResource(
                        when (pack) {
                            LyraModelManager.Pack.UVR_VOCAL -> R.drawable.sparks
                            LyraModelManager.Pack.BEAT_TRACKER -> R.drawable.graphic_eq
                            LyraModelManager.Pack.KUROMOJI_DICT -> R.drawable.translate
                        },
                    ),
                    title = { Text(pack.displayName) },
                    description = {
                        Text(
                            when (val s = state) {
                                is LyraModelManager.PackState.NotInstalled ->
                                    "${pack.description} • ${"%.1f".format(pack.approxSizeMb)} MB"
                                is LyraModelManager.PackState.Downloading ->
                                    "Downloading… ${(s.progress * 100).toInt()}%"
                                is LyraModelManager.PackState.Installed ->
                                    "Installed (${"%.1f".format(pack.approxSizeMb)} MB) — tap to remove"
                                is LyraModelManager.PackState.Failed ->
                                    "Failed: ${s.message} — tap to retry"
                            },
                        )
                    },
                    trailingContent = {
                        when (state) {
                            is LyraModelManager.PackState.Downloading ->
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            is LyraModelManager.PackState.Installed ->
                                Icon(painterResource(R.drawable.delete), contentDescription = "Remove")
                            else ->
                                Icon(painterResource(R.drawable.download), contentDescription = "Download")
                        }
                    },
                    onClick = {
                        when (state) {
                            is LyraModelManager.PackState.Downloading -> Unit
                            is LyraModelManager.PackState.Installed ->
                                LyraModelManager.delete(context, pack)
                            else -> scope.launch {
                                LyraModelManager.download(context, pack)
                            }
                        }
                    },
                )
            },
        )

        Spacer(Modifier.height(16.dp))

        IosSettingsGroup(
            title = "Smart Features",
            items = listOf(
                IosSettingsItem(
                    icon = painterResource(R.drawable.graphic_eq),
                    title = { Text("Lyra AI DJ Analysis") },
                    description = { Text("Tempo, beat grid & vocal-aware transitions") },
                    onClick = { navController.navigate("ai_dj_set") },
                ),
                IosSettingsItem(
                    icon = painterResource(R.drawable.lyrics),
                    title = { Text("Lyrics Style & Sync") },
                    description = { Text("Apple Music, Spicy Lyrics & Karaoke powered by Rust") },
                    onClick = { navController.navigate("settings/lyrics") },
                ),
                IosSettingsItem(
                    icon = painterResource(R.drawable.translate),
                    title = { Text("Advanced Translation APIs") },
                    description = { Text("Optional cloud keys (Groq, Gemini, OpenRouter, DeepL)") },
                    onClick = { navController.navigate("settings/ai") },
                ),
            ),
        )

        Spacer(Modifier.height(24.dp))
    }
}
