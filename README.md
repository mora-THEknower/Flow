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
  <img src="https://img.shields.io/github/license/mora-THEknower/Flow?style=flat-square&color=111111" alt="GPL-3.0">
  <br><br>
  <a href="https://github.com/mora-THEknower/Flow/releases/latest"><strong>Download APK</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#screenshots">Screenshots</a>
  &nbsp;&middot;&nbsp;
  <a href="#requirements">Requirements</a>
  &nbsp;&middot;&nbsp;
  <a href="#upgrading-from-7x">Upgrading</a>
  &nbsp;&middot;&nbsp;
  <a href="#building">Building</a>
</div>

<br>

Flow 8.0 is an Android music player forked from [Convx](https://github.com/cosmictaserdev-creator/Convx) and built around YouTube Music, local files, and offline playback. It ships as one Universal GMS APK with Google Cast and Android Auto enabled, no Discord or Last.fm integrations, and no donation prompts.

## Screenshots

<p align="center">
  <img src="docs/images/lyrics.png" alt="Synced lyrics" width="31%">
  &nbsp;
  <img src="docs/images/player.png" alt="Now playing" width="31%">
  &nbsp;
  <img src="docs/images/artist.png" alt="Artist page" width="31%">
</p>
<p align="center">
  <img src="docs/images/glass-tabs.png" alt="Expanded liquid glass tabs and mini player" width="48%">
  &nbsp;
  <img src="docs/images/glass-tabs-collapsed.png" alt="Collapsed mini player and tabs" width="48%">
</p>

## What changed from upstream Convx

- **Single Universal GMS APK** (`arm64-v8a` + `x86_64`) with Google Cast and Android Auto turned on by default. No separate per-phone builds.
- **Package ID set to `neo.omar.flow`** so existing Flow 7.x users can update in place with the same signing key.
- **Removed Discord RPC, Last.fm, and donation popups** along with their settings pages, routes, and background listeners.
- **JSON backup and import bridge** in Settings &rarr; Privacy &amp; Storage &rarr; Backup &amp; Restore. Exports playlists and liked songs as JSON, and reads Flow 7.x's local `downloads/index.json` read-only without touching old audio files.
- **Direct GitHub Releases updater** pointed at this repository, verified by SHA-256 and signing certificate before install.
- **Rebranded strings, icons, and links** to Flow, keeping GPL-3.0 and upstream attribution intact.

## Features

- Stream from YouTube Music, import playlists from Spotify or Apple Music links, or play local audio and SMB/WebDAV shares.
- Word-level synced lyrics from multiple providers with duet alignment, romanization, and translation.
- Tunable glass surfaces (blur radius, opacity, vibrancy, lens height, adaptive contrast) across the player, navigation bar, and menus.
- Offline downloads with FFmpeg decoder fallback (FLAC, ALAC, and formats MediaCodec skips).
- Crossfade, Automix, equalizer, tempo/pitch controls, and on-device ONNX audio analysis (`Beat This` and `Open-Unmix`).
- Looping canvas artwork and in-player video mode.
- Listen Together rooms, home-screen widgets, PiP, and Android Auto.

## Requirements

| | |
| --- | --- |
| Minimum Android | 8.0 Oreo (API 26) |
| Target SDK | 36 |
| Architectures | `arm64-v8a`, `x86_64` |
| Variant | GMS (Google Cast & Android Auto included) |
| Package ID | `neo.omar.flow` |
| APK size | ~125 MB (bundled ONNX models + both ABIs) |

If the in-app updater prompts on Android 14–16, grant **Install unknown apps** once and updates install directly.

## Upgrading from 7.x

Because Flow 8.0 uses a different playback and database engine than Flow 7.x, it avoids converting binary databases or moving cached audio directly.

1. Install the 8.0 APK over 7.x (same package ID and signing key).
2. Open **Settings &rarr; Privacy &amp; Storage &rarr; Backup &amp; Restore**.
3. Tap **Import Detected Flow 7.x Library** (reads `downloads/index.json` without deleting old files), or load a `flow-library-backup.json` file.
4. Re-download imported playlists natively through Flow 8.0.

## Building

Requires JDK 21, Android SDK 37.2, NDK `28.2.13676358`, and CMake `3.22.1`.

```bash
git clone https://github.com/mora-THEknower/Flow.git
cd Flow
./gradlew :app:assembleUniversalGmsRelease
```

Output lands in `app/build/outputs/apk/universalGms/release/`.

To sign your own release, place the keystore at `app/keystore/release.keystore` and set `STORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` in `local.properties` or environment variables.

## Credits & license

Maintained by **Omar Khaled**. Licensed under [GPL-3.0](LICENSE).

Based on [Convx](https://github.com/cosmictaserdev-creator/Convx) and the open-source libraries it builds on.
