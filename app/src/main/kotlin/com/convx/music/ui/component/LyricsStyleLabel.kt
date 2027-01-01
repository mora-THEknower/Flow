package com.convx.music.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.convx.music.R
import com.convx.music.constants.LyricsAnimationStyle

@Composable
fun lyricsStyleLabel(style: LyricsAnimationStyle): String = when (style) {
    LyricsAnimationStyle.APPLE_MUSIC -> "Apple Music"
    LyricsAnimationStyle.SPICY -> "Spicy Lyrics"
    LyricsAnimationStyle.KARAOKE_FLOW7 -> "Karaoke"
    LyricsAnimationStyle.ARCHIVE_TUNE -> stringResource(R.string.lyrics_animation_karaoke_apple)
}
