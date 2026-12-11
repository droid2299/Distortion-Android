# Distortion

[![Android build](https://github.com/droid2299/Distortion-Android/actions/workflows/android.yml/badge.svg?branch=main&event=push)](https://github.com/droid2299/Distortion-Android/actions/workflows/android.yml?query=branch%3Amain)
[![Latest stable release](https://img.shields.io/github/v/release/droid2299/Distortion-Android?label=release)](https://github.com/droid2299/Distortion-Android/releases/latest)
[![Android 10 and later](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](docs/USER-GUIDE.md#install-and-update)
[![GPL-3.0 license](https://img.shields.io/github/license/droid2299/Distortion-Android)](LICENSE.md)

**An open-source Material 3 Expressive music player for Android with 100% on-device AI.** Start immediately without an account for device audio, live radio and public music browsing, or connect Spotify for playback, your library and mixes — with full UI and feature parity in both modes.

[![Download for Android](https://img.shields.io/badge/Download_for_Android-ARMv8-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/droid2299/Distortion-Android/releases/download/v1.3.0/Distortion-1.3.0-ARMv8.apk)
[![Add to Obtainium](https://img.shields.io/badge/Add_to_Obtainium-Updates-6650A4?style=for-the-badge)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.distortion.music%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fdroid2299%2FDistortion-Android%22%2C%22author%22%3A%22droid2299%22%2C%22name%22%3A%22Distortion%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22%5EDistortion-%5B0-9%5D%2B%5C%5C%5C%5C.%5B0-9%5D%2B%5C%5C%5C%5C.%5B0-9%5D%2B-universal%5C%5C%5C%5C.apk%24%5C%22%2C%5C%22autoApkFilterByArch%5C%22%3Afalse%2C%5C%22includePrereleases%5C%22%3Afalse%7D%22%7D)
[![Website](https://img.shields.io/badge/Website-Overview-1ED760?style=for-the-badge)](https://droid2299.github.io/Distortion-Android/)

[All downloads](https://github.com/droid2299/Distortion-Android/releases/latest) · [Website](https://droid2299.github.io/Distortion-Android/) · [User guide](docs/USER-GUIDE.md) · [Changelog](CHANGELOG.md) · [Privacy counter](docs/ANONYMOUS_COUNTER.md) · [Report an issue](https://github.com/droid2299/Distortion-Android/issues/new)

## Why Distortion?

- **100% On-Device AI (No API keys or subscriptions):** Local Daily Mixes & Time-of-Day Daylist, **Distortion Wrapped** (7-slide animated story + PNG share card), **Smart Vibe Flow**, **Moods** audio classification, and **On-Device AI DJ** with Android AICore / **Gemini Nano** support.
- **Signed-In & Account-Free Parity:** Use **Continue without an account** for local FLAC/MP3 audio, live radio, and public catalogue browsing, or connect Spotify — with the exact same Material 3 Expressive screens.
- **Per-Headphone Auto-EQ & Acoustic Sleep Wind-Down:** Remembers custom EQ and spatial curves per Bluetooth/wired/speaker output, and fades gently into sleep with low-pass wind-down and Shake-to-Extend.
- **Zero-Cloud Encrypted Backup:** Export your local listening history into a passphrase-protected AES-256-GCM file you own.
- **Auditable Zero-ID Privacy:** Zero third-party tracking SDKs, zero device/user IDs, and zero IP logging. The optional opt-out active-user counter runs on an open-source 70-line Worker ([docs/anon_counter_worker.js](docs/anon_counter_worker.js)) and lets you inspect its exact ~28-byte payload right inside the app.

## Screenshots

### On-Device AI & Acoustics (v1.3.0)

| Daily Mixes & Daylist | Distortion Wrapped | On-Device AI DJ (Gemini Nano) |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v1.3.0/daily-mixes.jpg" width="215" alt="Daily Mixes screen"> | <img src="docs/screenshots/v1.3.0/wrapped.jpg" width="215" alt="Distortion Wrapped story"> | <img src="docs/screenshots/v1.3.0/ai-dj.jpg" width="215" alt="On-Device AI DJ screen"> |

| Moods Browser | Smart Vibe Flow | Per-Headphone Auto-EQ |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v1.3.0/moods.jpg" width="215" alt="Moods browser"> | <img src="docs/screenshots/v1.3.0/vibe-flow.jpg" width="215" alt="Smart Vibe Flow screen"> | <img src="docs/screenshots/v1.3.0/auto-eq.jpg" width="215" alt="Per-Headphone Auto-EQ"> |

| Smart Sleep Wind-Down | Zero-Cloud Encrypted Backup | Zero-ID Privacy Counter |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v1.3.0/sleep-timer.jpg" width="215" alt="Smart Sleep Timer"> | <img src="docs/screenshots/v1.3.0/encrypted-backup.jpg" width="215" alt="Encrypted Backup screen"> | <img src="docs/screenshots/v1.3.0/privacy-counter.jpg" width="215" alt="Zero-ID Anonymous User Count"> |

### Core Playback & Browsing

| Now Playing | Lyrics | Artist |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v1.0.2/now-playing.jpg" width="215" alt="Now Playing screen"> | <img src="docs/screenshots/v1.0.2/lyrics.jpg" width="215" alt="Lyrics screen"> | <img src="docs/screenshots/v1.0.2/artist.jpg" width="215" alt="Artist screen"> |

## Install

Distortion requires Android 10 or later. Spotify playback and private library features require an account. **Continue without an account** opens device audio, live radio and public catalogue browsing. Use **Download for Android** for most recent phones, or choose another APK under **Assets** in the latest release. **Add to Obtainium** tracks stable releases and selects the universal APK, which supports both ARM architectures.

| Device | APK suffix |
| --- | --- |
| Modern 64-bit Android phone or tablet, including recent Pixels | `-ARMv8.apk` |
| 32-bit ARM Android device | `-ARMv7.apk` |
| Android TV or Google TV | `-TV.apk` |
| Unsure which ARM version you have | `-universal.apk` |

Open the APK on your device. If Android asks, allow your browser or Files app to install it. To update an existing Distortion release, install the new APK over it to retain your app data. [Installation and update help](docs/USER-GUIDE.md#install-and-update)

## What you can do

- **Explore without an account.** Browse public songs, albums, artists and playlists alongside local audio and live radio. Connect Spotify for catalogue playback and your library.
- **Local AI without the cloud.** Generate Daily Mixes, Time-of-Day Daylists, Distortion Wrapped cards, mood tags, Vibe Flow queues, and prompt-driven AI DJ sets directly on your phone.
- **Control playback.** Swipe across the cover to change tracks, swipe up on the mini player to expand it, and swipe down to collapse it. Now Playing includes a wavy seek bar, synchronized lyrics, queue controls, AutoMix, and per-headphone Auto-EQ.
- **Match your system theme.** The Material 3 Expressive interface and home-screen widget follow Android's dynamic colors in Dark and Light themes.
- **Add playback sources.** Compatible extensions can provide alternative audio, downloads, or lyrics. Source and quality information reflects what the active source reports. [Extension user guide](docs/extensions/GUIDE.md)

Spotify playback uses Spotify's Web Player inside Distortion. Built-in audio processing such as AutoMix and the equalizer applies to eligible extension, downloaded, and device audio. [Playback and troubleshooting](docs/USER-GUIDE.md#playback-sources)

## Documentation

| I want to | Start here |
| --- | --- |
| Set up, update, or troubleshoot the app | [User guide](docs/USER-GUIDE.md) |
| Audit the zero-ID anonymous counter | [Anonymous counter guide](docs/ANONYMOUS_COUNTER.md) |
| Install or troubleshoot an extension | [Extension guide](docs/extensions/GUIDE.md) |
| Develop a compatible extension | [Extension API](docs/extensions/API.md) |
| Build, test, or understand the app | [Developer guide](docs/DEVELOPMENT.md) |
| Contribute a fix, translation, or bug report | [Contributing](CONTRIBUTING.md) |
| Build and publish a signed release | [Release guide](docs/RELEASING.md) |

## License and credits

Distortion is distributed under the [GNU General Public License v3.0](LICENSE.md). It is derived from [Myspoti](https://github.com/kota-zo/myspoti). The Immersive look and parts of the audio and UI work draw on [BitChord](https://github.com/kushagrasinghx/BitChord). [Full upstream and third-party notices](THIRD_PARTY_NOTICES.md)

Additional project credits include [Spotui](https://github.com/Spotui/Spotui) and [Metrolist](https://github.com/MetrolistGroup/Metrolist) for UI lineage, [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) for music videos, and [Reorderable](https://github.com/Calvin-LL/Reorderable) for queue drag controls. The app uses Material Icons and fonts including Manrope, with their [license texts](base/licenses).
