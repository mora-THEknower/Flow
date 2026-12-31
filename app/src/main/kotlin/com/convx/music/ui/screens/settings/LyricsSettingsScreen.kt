/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.convx.music.R
import com.convx.music.constants.AppleMusicLyricsBlurKey
import com.convx.music.constants.LyricsGlowEffectKey
import com.convx.music.constants.FlamingoBrightSingingWordsKey
import com.convx.music.constants.FlamingoWordSwellKey
import com.convx.music.constants.FlamingoGlowColorKey
import com.convx.music.constants.LyricsStandardBlurKey
import com.convx.music.ui.component.IosSettingsGroup
import com.convx.music.ui.component.IosSettingsItem
import com.convx.music.ui.ios.compat.Switch
import com.convx.music.ui.ios.compat.Text
import com.convx.music.utils.rememberPreference
import com.convx.music.utils.rememberEnumPreference
import com.convx.music.constants.LyricsAnimationStyle
import com.convx.music.constants.LyricsAnimationStyleKey
import com.convx.music.ui.component.EnumDialog
import com.convx.music.ui.component.ColorPickerDialog
import com.convx.music.ui.component.lyricsStyleLabel
import androidx.compose.runtime.saveable.rememberSaveable

/** Minimalist lyrics look & sources screen: calm 3-group layout with progressive disclosure. */
@Composable
fun LyricsSettingsScreen(navController: NavController) {
    val (animationStyle, selectAnimationStyle) = rememberEnumPreference(LyricsAnimationStyleKey, LyricsAnimationStyle.FLAMINGO)
    var showStyleDialog by rememberSaveable { mutableStateOf(false) }
    var showApiKeyField by rememberSaveable { mutableStateOf(false) }
    if (showStyleDialog) {
        EnumDialog(
            onDismiss = { showStyleDialog = false },
            onSelect = { selectAnimationStyle(it); showStyleDialog = false },
            title = stringResource(R.string.lyrics_animation_style),
            current = animationStyle,
            values = LyricsAnimationStyle.entries,
            valueText = { lyricsStyleLabel(it) },
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val credentials = remember(context) { context.getSharedPreferences("lyrics_credentials", android.content.Context.MODE_PRIVATE) }
    var paxKey by remember {
        mutableStateOf(
            com.convx.music.utils.LocalKeystoreVault.decrypt(
                credentials.getString("paxsenix_api_key", "").orEmpty()
            )
        )
    }
    val (glow, onGlowChange) = rememberPreference(LyricsGlowEffectKey, defaultValue = true)
    val (brightSingingWords, onBrightSingingWordsChange) = rememberPreference(FlamingoBrightSingingWordsKey, defaultValue = true)
    val (wordSwell, onWordSwellChange) = rememberPreference(FlamingoWordSwellKey, defaultValue = true)
    val (glowColorInt, onGlowColorChange) = rememberPreference(FlamingoGlowColorKey, defaultValue = Color.White.toArgb())
    val glowColor = Color(glowColorInt)
    var showGlowColorPicker by rememberSaveable { mutableStateOf(false) }
    val (appleBlur, onAppleBlurChange) = rememberPreference(AppleMusicLyricsBlurKey, defaultValue = true)
    val (standardBlur, onStandardBlurChange) = rememberPreference(LyricsStandardBlurKey, defaultValue = false)

    if (showGlowColorPicker) {
        ColorPickerDialog(
            initialColor = glowColor,
            title = stringResource(R.string.flamingo_glow_color),
            onDismiss = { showGlowColorPicker = false },
            onConfirm = {
                onGlowColorChange(it.toArgb())
                showGlowColorPicker = false
            },
            defaultColor = Color.White,
            onReset = {
                onGlowColorChange(Color.White.toArgb())
                showGlowColorPicker = false
            },
        )
    }

    SettingsPage(navController = navController, title = stringResource(R.string.lyrics), horizontalPadding = 16.dp) {
        IosSettingsGroup(title = "Style", items = listOf(
            IosSettingsItem(
                icon = painterResource(R.drawable.lyrics),
                title = { Text(stringResource(R.string.lyrics_animation_style)) },
                description = { Text(lyricsStyleLabel(animationStyle)) },
                onClick = { showStyleDialog = true },
            ),
        ))
        LyricsFontSettings()
        IosSettingsGroup(
            title = "Effects",
            items = buildList {
                add(
                    IosSettingsItem(
                        icon = painterResource(R.drawable.sparks),
                        title = { Text(stringResource(R.string.lyrics_glow_effect)) },
                        trailingContent = { Switch(checked = glow, onCheckedChange = onGlowChange) },
                        onClick = { onGlowChange(!glow) },
                    ),
                )
                add(
                    IosSettingsItem(
                        icon = painterResource(R.drawable.sliders),
                        title = { Text(stringResource(R.string.apple_music_lyrics_blur)) },
                        trailingContent = { Switch(checked = appleBlur, onCheckedChange = onAppleBlurChange) },
                        onClick = { onAppleBlurChange(!appleBlur) },
                    ),
                )
                add(
                    IosSettingsItem(
                        icon = painterResource(R.drawable.tune),
                        title = { Text(stringResource(R.string.standard_lyrics_blur)) },
                        trailingContent = { Switch(checked = standardBlur, onCheckedChange = onStandardBlurChange) },
                        onClick = { onStandardBlurChange(!standardBlur) },
                    ),
                )
                if (animationStyle == LyricsAnimationStyle.FLAMINGO) {
                    add(
                        IosSettingsItem(
                            icon = painterResource(R.drawable.lyrics),
                            title = { Text(stringResource(R.string.flamingo_bright_singing_words)) },
                            trailingContent = { Switch(checked = brightSingingWords, onCheckedChange = onBrightSingingWordsChange) },
                            onClick = { onBrightSingingWordsChange(!brightSingingWords) },
                        ),
                    )
                    add(
                        IosSettingsItem(
                            icon = painterResource(R.drawable.graphic_eq),
                            title = { Text(stringResource(R.string.flamingo_word_swell)) },
                            trailingContent = { Switch(checked = wordSwell, onCheckedChange = onWordSwellChange) },
                            onClick = { onWordSwellChange(!wordSwell) },
                        ),
                    )
                    add(
                        IosSettingsItem(
                            icon = painterResource(R.drawable.palette),
                            title = { Text(stringResource(R.string.flamingo_glow_color)) },
                            trailingContent = {
                                Box(
                                    Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(glowColor)
                                        .border(1.dp, Color.Gray.copy(alpha = 0.5f), CircleShape),
                                )
                            },
                            onClick = { showGlowColorPicker = true },
                        ),
                    )
                }
            },
        )
        IosSettingsGroup(title = "Sources", items = listOf(
            IosSettingsItem(
                icon = painterResource(R.drawable.list),
                title = { Text("Provider order") },
                description = { Text("Reorder or toggle lyrics sources") },
                onClick = { navController.navigate("settings/content/advanced") },
            ),
            IosSettingsItem(
                icon = painterResource(R.drawable.key),
                title = { Text("PaxSenix API key") },
                description = { Text(if (paxKey.isBlank()) "Optional" else "Configured") },
                onClick = { showApiKeyField = !showApiKeyField },
            ),
        ))
        if (showApiKeyField) {
            Spacer(Modifier.height(8.dp))
            com.convx.music.ui.ios.compat.OutlinedTextField(
                value = paxKey,
                onValueChange = {
                    paxKey = it
                    val trimmed = it.trim()
                    val encoded = if (trimmed.isEmpty()) "" else com.convx.music.utils.LocalKeystoreVault.encrypt(trimmed)
                    credentials.edit().putString("paxsenix_api_key", encoded).apply()
                },
                label = { Text("PaxSenix API key") },
                supportingText = { Text("For Spotify and Musixmatch sources") },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            )
        }
        Spacer(Modifier.height(32.dp))
    }
}
