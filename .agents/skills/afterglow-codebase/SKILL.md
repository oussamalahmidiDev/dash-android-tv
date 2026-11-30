---
name: afterglow-codebase
description: >-
  Fast reference for the DASH (tv.afterglow) Android TV codebase: module layout,
  Media3 playback and audio pipeline, D-pad focus architecture, Stremio/IPTV/Torrent
  data flow, and offline Gradle commands. Use when exploring, debugging, or modifying
  files in this repository so you can jump straight to the right files and symbols.
---

# DASH (`tv.afterglow`) Codebase Guide

Skip broad repository scans by using this map to jump directly to the relevant files and symbols.

## Environment & Verification Commands

- **Toolchain paths:**
  - `JAVA_HOME=/Users/olahmidi/Library/Java/JavaVirtualMachines/corretto-21.0.9/Contents/Home`
  - `GRADLE_USER_HOME=/Users/olahmidi/Documents/Codex/2026-11-09/i-w/work/toolchain/gradle-user`
- **Shell note:** `rg` is not installed; use `grep -rn` or `find`.
- **Unit tests (`app/src/test/java/tv/afterglow/`):**
  ```bash
  GRADLE_USER_HOME=/Users/olahmidi/Documents/Codex/2026-11-09/i-w/work/toolchain/gradle-user \
  JAVA_HOME=/Users/olahmidi/Library/Java/JavaVirtualMachines/corretto-21.0.9/Contents/Home \
  ./gradlew testDebugUnitTest --offline --console=plain
  ```
- **Signed release APK build:** Pass `AFTERGLOW_KEYSTORE=/Users/olahmidi/Documents/Codex/2026-11-09/i-w/work/toolchain/signing/afterglow.p12` and `AFTERGLOW_STORE_PASSWORD` (from `toolchain/signing/password`) and run `./gradlew assembleRelease --offline`, then serve `app/build/outputs/apk/release/` over HTTP on the LAN IP. (Never serve `app-debug.apk` for an upgrade; its Android Debug certificate conflicts with the `Afterglow Personal Release` key on the TV.)
- **Test files:** `ContinueWatchingTest.kt`, `FeedsTest.kt`, `PlaybackAudioTest.kt`, `PlaybackSeekTest.kt`, `PlaybackSubtitlesTest.kt`, `SearchTabsTest.kt`, `SourceSelectionTest.kt`, `TorrentCacheTest.kt`.

## UI & Navigation Architecture

- **Root state & routing (`TvUi.kt`, `AfterglowViewModel.kt`):**
  - `MainActivity` sets `volumeControlStream = AudioManager.STREAM_MUSIC` and exits playback on `Lifecycle.Event.ON_STOP`.
  - `TvApp` renders in priority order when playback is absent or minimized: `DashSplash` -> `WelcomeSetup` -> `SettingsScreen` (`sourceSetup`) -> `DetailScreen` (`details`) -> `GroupsScreen` (`classify`) -> `CatalogScreen` / `ContinueScreen` (`catalog`) -> tabbed scaffold (`Navigation` + `BrowseScreen` / `LiveScreen` / `SearchScreen` / `SettingsScreen`).
  - `PlaybackScreen` overlays fullscreen or as a `BottomEnd` mini-player when `playerMinimized` is true.
- **D-pad focus system (`TvUi.kt`):**
  - `FocusScope(memory, scope, entry)` provides `FocusArea`. `FocusArea.settled` prevents `RemoteButton`'s `LaunchedEffect` from re-stealing focus when `LazyColumn`/`LazyRow` items re-enter composition or `enabled` toggles. If a remembered `area.target` doesn't mount within 2 frames, `FocusScope` clears `target = null` so `preferred` can focus.
  - `RemoteButton` tracks `keyPressStartedHere` in `onPreviewKeyEvent` so a trailing `KeyUp` after a long-press dialog/popup opens cannot accidentally trigger the newly focused button.
  - `Browse.kt` (`ContinueCard`) cancels inline removal confirmation if focus leaves the card.
  - `Screens.kt` (`DetailScreen`) wires `seasonRowFocus` and `episodesListFocus` (`focusRestorer()`) across all `EpisodeCard`s.
  - `Screens.kt` (`SettingsScreen`) scrolls to top and focuses `sectionEntry` when clicking **Edit** on an add-on, and uses `FlowRow` for subtitle language options.

## Playback & Audio Pipeline (`Playback.kt`, `Torrent.kt`, `TorrentCache.kt`)

- **Preparation (`PlaybackScreen`):**
  - Direct streams (`source.url != null`) use `direct()` (`OkHttpDataSource` wrapped in `DefaultDataSource` with redirect following and custom headers).
  - Torrent streams (`source.magnet != null`) lock `TorrentEngine.exclusive`, fetch metadata (selecting `fileIndex` or prompting file picker), and read via `TorrentMediaDataSource` -> `TorrentDataSource` + 400 MB `TorrentCache`.
- **Player & Volume (`makePlayer`):**
  - Uses `DefaultLoadControl` (`InitialBufferMs = 1_000`, `RebufferMs = 2_000`, `LiveRewindMs = 30_000L` back buffer), `AUDIO_OFFLOAD_MODE_DISABLED`, and `setEnableDecoderFallback(true)`.
  - `PcmPreferredAudioSink` + `shouldAllowAudioPassthrough` (active when `model.audioPassthrough == false`) suppresses compressed passthrough when `MediaCodecUtil.getDecoderInfosSoftMatch` finds a supporting decoder and PCM is supported, keeping OS `STREAM_MUSIC` and `player.volume` working on surround tracks while preserving passthrough fallback when no decoder exists.
- **Overlay, Live TV & Pickers (`Video`):**
  - `closeFocus`, `timelineFocus`, and `playButtonFocus` are linked vertically; `DPAD_UP` on `video/close` hides controls safely via `LaunchedEffect(minimized, visible)` -> `hiddenFocus.tryFocus()`.
  - `SubtitleFloatingPicker`, `TrackPicker` (formatted with channel count & codec), and `SourceFloatingPicker` render in focusable `Popup`s and restore focus to `subtitleFocus`, `audioFocus`, or `sourceFocus` on close (`returningToControl`).
  - Series playback exposes a **Next episode** control (`model.openEpisodeSources`); Live TV supports `CH+`/`CH-` (`model.switchLiveChannel`) and displays the active EPG program (`model.currentLiveProgram`).
  - Movies and TV Shows tabs include a `Categories` genre filter (`extractBrowseCategories`, `filterTitlesByCategory`).
  - Direct streams probe extensionless HLS/DASH URLs with `HEAD` + `Range` `GET` sniffing (`sniffStreamMimeType`); external subtitles sort cues and join overlapping lines via `activeSubtitleText`.

## Data & Persistence (`Library.kt`, `Stremio.kt`, `Feeds.kt`, `Store.kt`, `Network.kt`)

- **Add-ons (`Stremio.kt`):** Standard Stremio v3 endpoints (`manifest.json`, `catalog`, `meta`, `stream`, `subtitles`), defaults `CINEMETA_MANIFEST` and `OPENSUBTITLES_MANIFEST`.
- **IPTV (`Feeds.kt`):** `parseM3u` (supports `#EXTINF`, `#EXTGRP`, gzip via `openFeed`, up to 100k entries), `playlistTitles` (groups `Kind.SERIES` `SxxExx` episodes), and `parseXmltv`.
- **Caching & Encryption (`Library.kt`, `Store.kt`):**
  - `Library.sources` caches stream results in memory for 30 minutes (`1_800_000L` ms) unless `force = true`.
  - `Store` persists JSON payloads in Room (`afterglow.db`) split into 128 KB chunks encrypted with AES/GCM via `AndroidKeyStore`.
