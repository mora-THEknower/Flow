<div align="center">
  <img src="docs/images/banner.jpg" alt="Flow" width="100%">

# Flow

---

**An open-source Android music player with a calm, liquid glass interface and Apple-fluid physics.**

<br>

<a href="https://github.com/mora-THEknower/Flow/releases/latest">
  <img src="https://img.shields.io/github/v/release/mora-THEknower/Flow?style=for-the-badge&logo=android&logoColor=white&label=DOWNLOAD&color=3B5BDB" alt="Download Latest Release">
</a>
<a href="https://github.com/mora-THEknower/Flow/stargazers">
  <img src="https://img.shields.io/github/stars/mora-THEknower/Flow?style=for-the-badge&logo=github&logoColor=white&label=STARS&color=212529" alt="GitHub Stars">
</a>
<a href="https://github.com/mora-THEknower/Flow/network/members">
  <img src="https://img.shields.io/github/forks/mora-THEknower/Flow?style=for-the-badge&logo=github&logoColor=white&label=FORKS&color=343A40" alt="GitHub Forks">
</a>
<a href="https://github.com/mora-THEknower/Flow/releases">
  <img src="https://img.shields.io/github/downloads/mora-THEknower/Flow/total?style=for-the-badge&logo=github&logoColor=white&label=TOTAL%20DOWNLOADS&color=40C057" alt="Total Downloads">
</a>

<br><br>

<a href="#building">Contributing</a> &middot; <a href="https://github.com/mora-THEknower/Flow/releases">Releases</a> &middot; <a href="https://github.com/mora-THEknower/Flow/issues">Issues</a>

<br>

<a href="LICENSE">
  <img src="https://img.shields.io/badge/license-GPL--3.0-E8590C?style=flat-square" alt="License GPL-3.0">
</a>
<img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+">
<img src="https://img.shields.io/badge/ABI-arm64--v8a-1F2937?style=flat-square" alt="arm64-v8a">
<img src="https://img.shields.io/badge/Kotlin%20%2B%20Rust-Native-7F52FF?style=flat-square" alt="Kotlin and Rust">

</div>

<br>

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
| **Liquid Glass & Apple Motion** | Frosted refractive glass across the player, mini bar, navigation pill, and sheets with WWDC18/WWDC23 perceptual springs, momentum projection, rubber-banding, and 1:1 Predictive Back gestures. |
| **Zero-Copy Rust Lyrics Engine** | Word-by-word synced lyrics across 4 styles (`Apple Music`, `Spicy`, `Karaoke`, `Karaoke Apple`) powered by shared-memory `DirectByteBuffer` Rust (`libflow_lyrics.so`), supporting RTL Arabic, LTR English, duet alignment, romanization, and translation. |
| **Playback & Audio** | Crossfade, Automix, equalizer, tempo/pitch controls, wavy seekbar, and on-demand **Lyra AI Packs** (Stem Separation, Beat Tracker, Japanese Kuromoji dictionary). |
| **Private Offline Downloads** | Songs stay strictly inside Flow's private app cache by default (optional public export toggle OFF), plus local folder scanning and FLAC/ALAC playback. |
| **Canvas, Cast & Auto** | Animated canvases, in-player video mode, Google Cast, Android Auto, Picture-in-Picture, lock-screen controls, and widgets. |
| **Adaptive Icons & Fast Launch** | 13 custom gradient adaptive icons with Android 13+ themed support, R8 Full Mode, compact ART startup/baseline profiles, and instant cold start. |
| **Verified In-App OTA** | Built-in GitHub Releases updater with SHA-256 and signing-certificate verification before install. |

## Requirements

| | |
| --- | --- |
| Minimum Android | 8.0 Oreo (API 26) |
| Compile / Target SDK | 37 / 36 |
| Architecture | `arm64-v8a` |
| Variant | GMS (Google Cast & Android Auto included) |
| Package ID | `neo.omar.flow` |
| APK Size | ~49.4 MB (on-demand AI packs) |

## Building

Requires JDK 21, Android SDK 37, NDK `28.2.13676358`, and Rust (`cargo-ndk`).

```bash
git clone https://github.com/mora-THEknower/Flow.git
cd Flow
./gradlew :app:assembleUniversalGmsRelease
```

The release APK lands in `app/build/outputs/apk/universalGms/release/`.

## License & Attribution

Maintained by **Omar Khaled**. Licensed under **[GPL-3.0](LICENSE)**.

Based on [Convx](https://github.com/cosmictaserdev-creator/Convx) and the open-source projects it builds upon.
