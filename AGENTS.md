# DASH (Afterglow) — Android TV App

Kotlin + Jetpack Compose Android TV streaming app (`applicationId = "tv.afterglow"`, package `tv.afterglow`).
No `rg` is installed in this shell environment; use `grep -rn` or `find`.

## Build & Unit Tests

Run Gradle with Java 21 and the pre-populated `toolchain/gradle-user` cache:

```bash
GRADLE_USER_HOME=/Users/olahmidi/Documents/Codex/2026-11-09/i-w/work/toolchain/gradle-user \
JAVA_HOME=/Users/olahmidi/Library/Java/JavaVirtualMachines/corretto-21.0.9/Contents/Home \
./gradlew testTvDebugUnitTest testPhoneDebugUnitTest --offline
```

To compile and package the signed TV release APK (matching the installed TV certificate `CN=Afterglow Personal Release`), pass `AFTERGLOW_KEYSTORE` and `AFTERGLOW_STORE_PASSWORD` from `../toolchain/signing/` and run `assembleTvRelease`.

When finishing a task that modifies app code, build `assembleTvRelease` (`app/build/outputs/apk/tv/release/app-tv-release.apk`) and install it directly onto the Android TV over ADB (`/opt/homebrew/bin/adb connect 192.168.1.61:5555 && /opt/homebrew/bin/adb -s 192.168.1.61:5555 install -r app/build/outputs/apk/tv/release/app-tv-release.apk`).

## Source Map (`app/src/main/java/tv/afterglow/`)

| File | Responsibility |
| :--- | :--- |
| `Models.kt` | Core models (`Title`, `Episode`, `Source`, `Subtitle`, `Shelf`, `Resume`, `Addon`, `PlayRequest`, `Kind`), `latestResumes`, `playbackKey`. |
| `AfterglowViewModel.kt` | App state (`Tab`, `Details`, `PlayRequest`), setup, catalog refresh, search, source discovery/switching, progress & favorites. |
| `TvUi.kt` | `MainActivity`, theme/colors, `FocusMemory` / `FocusArea` / `FocusScope` / `RemoteButton`, `TvApp`, `Navigation`, `Artwork`, `CatalogScreen`. |
| `Playback.kt` | `PlaybackScreen`, `Video`, `makePlayer`, `PcmPreferredAudioSink`, `SubtitleFloatingPicker`, `TrackPicker`, `SourceFloatingPicker`, `MiniPlayerControls`, SRT/VTT `parseSubtitles`. |
| `Browse.kt` | `browseShelves`, `BrowseScreen`, `BrowseShelf`, `ShelfStrip`, `PortraitCard`, `ContinueCard`, `ChannelCard`, `ContinueScreen`. |
| `Spotlight.kt` | `SpotlightColumn`, `FeaturedCarousel`, `SpotlightBackdrop`, `SpotlightTitle`, `SpotlightAction`. |
| `Screens.kt` | `LiveScreen`, `SettingsScreen`, `GroupsScreen`, `DetailScreen`, `SourcePicker`, `TvField`, `TvTextEntry`. |
| `Search.kt` | `SearchScreen`, `shouldShowSearchFilterTabs`. |
| `Setup.kt` | `DashSplash`, `WelcomeSetup`, `ConfirmDashAction`. |
| `SourceDetails.kt` | `sourceQuality`, `seedCount`, `SourceHealthDot`, `SourceDetails`. |
| `TvIcons.kt` | `TvGlyph`, `Glyph`, `IconAction`. |
| `Library.kt` | `LocalLibrary`, `Library` (catalogs, M3U/XMLTV import, 30-min source cache, subtitles, persistence). |
| `Feeds.kt` | `parseM3u`, `playlistTitles`, `parseXmltv`, `guessMime`, `openFeed`. |
| `Network.kt` | `Network` (`OkHttpClient` with `allowHttp` enforcement). |
| `Stremio.kt` | `Stremio` addon client (`manifest.json`, `catalog`, `meta`, `stream`, `subtitles`) + `CINEMETA_MANIFEST` / `OPENSUBTITLES_MANIFEST`. |
| `Store.kt` | `Store` / `AfterglowDatabase` (Room + AES-GCM `AndroidKeyStore` encrypted storage). |
| `Torrent.kt` | `TorrentEngine`, `TorrentDataSource` (jlibtorrent session & piece-window streaming). |
| `TorrentCache.kt` | `TorrentCache` (400 MB persistent LRU piece/metadata cache). |

## Key Engineering Invariants

- **D-pad focus (`TvUi.kt`):** All interactive TV controls go through `RemoteButton` inside a `FocusScope(memory, scope)`. `FocusArea.settled` ensures initial focus restoration happens once per scope mount (and clears `target` after 2 frames if missing) so scrolling `LazyColumn`/`LazyRow` or toggling `enabled` never yanks focus back. Never call `FocusRequester.requestFocus()` synchronously before recomposition attaches a conditional node; use `LaunchedEffect` + `tryFocus()`.
- **Media3 Audio & Volume (`Playback.kt`, `TvUi.kt`):** `MainActivity` sets `volumeControlStream = AudioManager.STREAM_MUSIC` without overriding `onKeyDown` volume keys (preserving HDMI-CEC and standard Android TV routing), and only exits playback on `ON_STOP` for torrent streams. `makePlayer` wraps `AudioSink` with `PcmPreferredAudioSink` unless `audioPassthrough` is enabled in Settings > Advanced, so surround streams with an available `MediaCodec` decoder decode to PCM (keeping system/player volume responsive) while falling back to passthrough if no decoder exists.
- **On-demand codebase skill:** Activate the `afterglow-codebase` skill (`.agents/skills/afterglow-codebase/SKILL.md`) for detailed architecture notes, D-pad wiring, and test locations.
