<div align="center">
  <img src="docs/images/banner.jpg" alt="Flow" width="100%">
  <br><br>
  <a href="https://github.com/mora-THEknower/Flow/releases/latest">
    <img src="https://img.shields.io/github/v/release/mora-THEknower/Flow?style=flat-square&label=release&color=111111" alt="Latest Release">
  </a>
  <a href="https://github.com/mora-THEknower/Flow/releases">
    <img src="https://img.shields.io/github/downloads/mora-THEknower/Flow/total?style=flat-square&label=downloads&color=111111" alt="Total Downloads">
  </a>
  <img src="https://img.shields.io/badge/android-8.0%2B%20(API%2026)-111111?style=flat-square" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/abi-arm64--v8a%20%7C%20x86__64-111111?style=flat-square" alt="Universal ABI">
  <img src="https://img.shields.io/badge/license-GPL--3.0-111111?style=flat-square" alt="GPL-3.0">
  <br><br>
  <a href="https://github.com/mora-THEknower/Flow/releases/latest"><strong>Download APK</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#screenshots">Screenshots</a>
  &nbsp;&middot;&nbsp;
  <a href="#features">Features</a>
  &nbsp;&middot;&nbsp;
  <a href="#requirements">Requirements</a>
  &nbsp;&middot;&nbsp;
  <a href="#building">Building</a>
</div>

<br>

**Flow** is an open-source Android music player built for smooth playback, tactile glass UI, and zero clutter. Stream from YouTube Music, play local files or network shares, follow word-level synced lyrics, and save tracks offline—all in a single Universal APK with Google Cast and Android Auto ready out of the box.

No ads. No donation popups. No Discord or Last.fm background services.

## Screenshots

<p align="center">
  <img src="docs/images/lyrics.png" alt="Word-by-word synced lyrics" width="31%">
  &nbsp;
  <img src="docs/images/player.png" alt="Now playing with wavy progress bar" width="31%">
  &nbsp;
  <img src="docs/images/artist.png" alt="Artist page" width="31%">
</p>
<p align="center">
  <img src="docs/images/glass-tabs.png" alt="Expanded liquid glass tabs and mini player" width="48%">
  &nbsp;
  <img src="docs/images/glass-tabs-collapsed.png" alt="Collapsed mini player and tabs" width="48%">
</p>

## Features

| | |
| --- | --- |
| **Glass UI & Motion** | Frosted, refractive surfaces across the player, mini bar, navigation capsule, and menus with sliders for blur, opacity, vibrancy, lens height, and adaptive contrast. |
| **Word-Level Lyrics** | Multi-provider synced lyrics with per-syllable highlighting, duet alignment, romanization, and translation. |
| **Playback & Audio** | Crossfade, Automix, equalizer, tempo/pitch controls, wavy seekbar, and on-device ONNX audio analysis (`Beat This` & `Open-Unmix`). |
| **Offline & Local** | Download songs and playlists for offline playback, scan local folders, and play FLAC/ALAC via FFmpeg fallback. |
| **Canvas & Video** | Looping animated artwork canvases and in-player video mode. |
| **Cast & Auto** | Google Cast, Android Auto, Picture-in-Picture, lock-screen controls, and home-screen widgets. |
| **Imports & Shares** | Import playlists from Spotify and Apple Music, stream from SMB/WebDAV servers, and sync sessions with Listen Together. |
| **JSON Backup** | Export and import playlists and liked songs as clean, readable JSON files. |
| **Adaptive Icon & Fast Launch** | Monochrome themed icon support for Android 13+ wallpapers and instant cold start with no intro delay. |
| **Verified Updates** | Built-in GitHub Releases updater with SHA-256 and signing-certificate checks before install. |

## Requirements

| | |
| --- | --- |
| Minimum Android | 8.0 Oreo (API 26) |
| Target SDK | 36 |
| Architectures | `arm64-v8a`, `x86_64` (single Universal APK) |
| Variant | GMS (Google Cast & Android Auto included) |
| Package ID | `neo.omar.flow` |
| APK size | ~125 MB (bundled ONNX models + both ABIs) |

If the in-app updater prompts on Android 14–16, allow **Install unknown apps** once and updates install directly.

## Building

Requires JDK 21, Android SDK 37.2, NDK `28.2.13676358`, and CMake `3.22.1`.

```bash
git clone https://github.com/mora-THEknower/Flow.git
cd Flow
./gradlew :app:assembleUniversalGmsRelease
```

The APK lands in `app/build/outputs/apk/universalGms/release/`.

To sign your own release, place the keystore at `app/keystore/release.keystore` and set `STORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` in `local.properties` or environment variables.

## Credits & license

Maintained by **Omar Khaled**. Licensed under [GPL-3.0](LICENSE).

Based on [Convx](https://github.com/cosmictaserdev-creator/Convx) and the open-source libraries it builds on.
