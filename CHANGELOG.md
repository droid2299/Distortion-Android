# Distortion changelog

## Unreleased

## 1.3.1

- **Google Cast & Spotify Connect reliability (#87):** Fixed Cast device playback handoff and session reliability reported by users.
- **Data Safety, Account Isolation & Encrypted Backup Hardening:** Enforced strict Spotify account owner verification on restore, isolated Guest and Signed-In listening histories across account switches and logouts, preserved shared local playlist edits during Guest Replace restores, added strict pre-write validation with atomic rollback/recovery fences, and ensured durable playlist writes with no false save success.
- **Safer, Faster On-Device Library Hygiene:** Split exact-URI duplicates from possible matches (preserving studio vs. live/remix versions), required authoritative missing-file verification before offering to prune links (defaulting all selections unchecked), enforced an exact 60-day recency window with separate playback-start tracking for stale offline downloads, moved batch cleanups off the UI thread with lazy lists and live progress, reported exact committed/skipped/failed counts with double-submit protection, and ensured explicit rescans refresh MediaStore and recheck permissions cleanly.

Spotify playback still uses the existing Web Player. Catalogue availability depends on Spotify and requires an up-to-date Android System WebView. No DRM, licensing or playback-engine changes are included.

## 1.3.0

- **100% On-Device AI Suite (Signed-In & Guest parity):** Added local Daily Mixes & Time-of-Day Daylist, **Distortion Wrapped** (7-slide animated story + 1080×1920 PNG share card), **Smart Vibe Flow** (energy-curve DJ, Match Vibe, skip-aware shuffle), **On-Device Audio Mood Tagging & Moods Browser**, and **On-Device AI DJ** with Android AICore / **Gemini Nano** integration on supported Pixel & Android devices.
- **Per-Headphone Auto-EQ & Adaptive Acoustics:** Automatically detects connected Bluetooth, wired, USB, and speaker outputs and applies your saved per-device EQ curve and spatial width seamlessly.
- **Smart Sleep Timer & Acoustic Wind-Down:** Gradually softens audio with a low-pass wind-down filter as the sleep timer nears zero, plus optional Shake-to-Extend.
- **Zero-Cloud Encrypted Listening Backup:** Export and restore local listening history and preferences into an offline PBKDF2-SHA256 + AES-256-GCM encrypted backup file you control.
- **Zero-ID Opt-Out Anonymous User Counter:** Transparent, open-source active-user counter (`docs/anon_counter_worker.js`) using strictly local UTC calendar deduplication—zero device IDs, zero IP logging, zero listening data, inspectable ~28-byte payload, and one-tap opt-out in Settings or Guest Library.
- **Material 3 Expressive & Signed-In/Guest Parity:** Standardized immersive artist/detail screens across Signed-In and Guest modes and adopted Material 3 Expressive spring motion, morphing shapes, and tonal containers across new screens, with full localization across 6 languages (`en`, `pt-PT`, `pt-BR`, `es`, `fr`, `de`).

Spotify playback still uses the existing Web Player. Catalogue availability depends on Spotify and requires an up-to-date Android System WebView. No DRM, licensing or playback-engine changes are included.

## 1.2.0

- **Account-free listening & library:** Play public catalogue tracks through compatible audio extensions, manage extensions directly from Library, save device-only catalogue bookmarks, build a Guest Listening Mix, manage local playlists with safe ordering and duplicate cleanup, browse dated releases from recent guest artists, and search with private device-only search history and voice input.
- **Guest isolation & Android Auto:** Guest listening history stays separate from Spotify accounts, guest playback errors now explain what failed and offer recovery actions, and Android Auto exposes guest history and device playlists.
- **Security & privacy hardening:** Protected offline encryption keys against transient Android Keystore errors, disabled Android 12+ cloud/device-to-device backups for app data, enforced HTTPS and strict Spotify host checks on Jam/invite short links and WebView DRM/login flows, isolated extension pages in dedicated WebView profiles, hardened extension media/DASH URL allowlists and archive zip-bomb checks, and redacted URL tokens and cookies from diagnostic reports.
- **Playback, storage & AutoMix reliability:** Moved startup store loading and disk writes off the main thread, consolidated shared HTTP connection pooling with Data Saver support, added network wake locks for local/radio streaming, fixed MediaSession progress throttling, reduced AutoMix decoder peak RAM and hardened DSP/ONNX lifecycle safety, migrated Guest Saved Library to atomic JSON files with automatic migration, and added bounded compaction to local listen history.
- **Immersive UI standardization & polish:** Retired the legacy Classic UI stack (~15k LOC removed) so all users run the Material You Immersive interface, gated the in-app language picker to locales with ≥80% translation coverage, and extracted unit-tested controllers from the playback manager.

Spotify playback still uses the existing Web Player. Catalogue availability depends on Spotify and requires an up-to-date Android System WebView. No DRM, licensing or playback-engine changes are included.

## 1.1.0

- Redesigned onboarding and sign-in error screens with Material 3 cards, system colors and standard buttons, with scrolling for small screens and large text.
- Use **Continue without an account** for device audio, including FLAC, live radio and public Spotify catalogue browsing. The guest choice survives restarts, and Connect Spotify remains available for playback and private library features.
- Search songs, albums, artists and public playlists without signing in. Open metadata pages, follow related artists and load more results. Browse uses an isolated anonymous browser profile and cannot modify your Spotify library or control its player.
- Explore **Discovered On** playlists on artist pages. Discovery and related-artist sections have independent loading, retry and cache handling, and stale requests cannot replace a newer artist's results.
- Fixed Spotify email-code sign-in failing or remaining on a loading screen. Sign-in uses the system WebView presentation and restores the desktop player after authentication.
- Hardened Spotify requests: credentialed requests require HTTPS and cannot redirect; safe reads share a bounded credential renewal, while writes are never automatically replayed after an uncertain result.
- Moved catalogue parsing and connection cleanup off the UI thread and kept catalogue lifecycle events separate from playback state.

Spotify playback still uses the existing Web Player. Catalogue availability depends on Spotify and requires an up-to-date Android System WebView. No DRM, licensing or playback-engine changes are included.

## 1.0.3

- Adaptive Set builds a queue around a 15- to 60-minute target and an optional closing track. It adjusts upcoming tracks after skips or connection changes and shows a live estimate in the player queue. It uses downloads and device audio, with optional streaming from compatible audio extensions.
- Build a Mix combines recommendations from up to four artists or songs. Choose a familiarity level, preview the results, or save them as a Spotify playlist.
- Offline Favorites brings downloads and device audio together. Optional automatic downloads can save recent favorites through a compatible extension within a storage budget.
- Monthly Recap shows listening time and top tracks recorded on your device. Share a recap image or save eligible tracks as a private playlist.
- Standardized spacing across Material You screens and aligned the full player's transport controls and volume slider.

## 1.0.2

- Redesigned Home with a Quick Access grid, stacked Recently Played cards, and a mix of large artwork cards and compact recommendations.
- Brought the same Material You colors and shapes to New, Radio, Search, Library, settings, detail pages, and player surfaces.
- Low-memory devices now reduce startup preloading, motion, and artwork effects automatically. This mode also disables Canvas and limits music video resolution.
- Fixed Home retry handling so repeated Spotify errors no longer stop automatic recovery early.
- Kept search results separate across account sessions and cleared results immediately when the search field is emptied.
- Prevented a late radio response from replacing a queue that had already changed.
- Reduced background requests, duplicate disk writes, and layout work on Home.

## 1.0.1

- Added a Genius switch in Lyrics settings to control song meanings, annotations, and fallback lyrics.
- Improved AutoMix's settling animation and stopped its visual updates when Distortion goes into the background.
- Kept the full player's controls in place in portrait, including when the volume slider is hidden.
- Dropping a track above the queue moves it to the front.
- Canvas releases its video decoder in the background and prefers a lower resolution in Battery Saver.
- Fixed an Android title-matching error that could prevent music video lookup.
- Reduced background Spotify sign-in checks. On an unmetered connection, Distortion can refresh an outdated Spotify query hash and retry the read once.

## 1.0.0

- Material You colors follow the Android system palette in the app and home-screen widget.
- Home organizes Your Mix, Continue Listening, and Recently Played. The bottom bar gives Home, New, Radio, Library, and Search their own tabs.
- Now Playing includes a wavy seek bar, synchronized lyrics, queue controls, and a Bluetooth output indicator.
- Swipe left or right on the artwork to change tracks. Swipe up on the mini player to expand it, or swipe down on the full player to collapse it with a continuous artwork and controls transition.
- Compatible extensions can supply additional playback and lyrics sources. The app shows the active playback source, reported audio quality, and extension installation errors.
- Fixed a Spotify bridge startup race and an issue that could leave an older radio favorites list on disk.

If you have Distortion 2.4.1, download the v1.0.0 APK and install it over your existing app. The public package and signing key are the same. The older app's update check compares version names, so it will not offer the lower-numbered release automatically.
