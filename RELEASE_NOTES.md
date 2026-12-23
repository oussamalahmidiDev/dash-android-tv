# DASH 3.0.1 — Mobile Parity, Offline Downloads, Offline Indicator & macOS Edition

DASH 3.0.1 aligns the **Android Phone** edition with DASH TV v3.0, adds **offline downloads** matching the macOS app, introduces a native **macOS** desktop app (`DASH-3.0.1-arm64.dmg`), adds **multiple IPTV playlist** support and **FFmpeg audio decoding**, and adds a live **Offline indicator** across all three platforms.

## 📱 Android Phone Alignment with TV v3.0
- **Cards, Badges & Action Sheets:** Long-press any movie, show, Continue Watching card, or episode row to open a native bottom action sheet (`Play/Resume`, `Play from beginning`, `Choose source`, `Download/Cancel/Delete`, `Favorites`, `Mark as watched/unwatched`, `Remove from Continue Watching`). Portrait cards now display `year · genre`, watched checkmarks, and download badges; Continue Watching cards use episode thumbnails and full-width progress bars; Spotlight titles render full-color logos with a quick Watch/Play Offline action.
- **Redesigned Source Picker & Cards:** Added quality filter chips, `CC` filter, sort controls (`Best`, `Seeds`, `Size`), refresh button, and `Last used` highlight bar. Source cards now display cleaned release titles, preferred-quality stars, and structured seed, file size, origin, and CC badges.
- **Playback Parity:** Added automatic default audio language selection, automatic source failover + **"Try next source"** error recovery, **Up Next** 10-second auto-play countdown card, **Live Subtitle Sync** floating bar, torrent peer/seed/speed buffering stats, and upgraded in-player source picker.
- **Settings Parity:** Added **Default audio language** and **Source failover** options under **Settings → Advanced**.

## ⬇️ Offline Downloads (Android & macOS)
- **Fast Multi-Threaded HTTP & Torrent Downloads:** Supports 6-segment parallel HTTP range downloads (with automatic single-stream fallback) and `jlibtorrent` file-priority downloads with metadata cache reuse, persistent download queues with auto-resume on launch, and direct offline playback (`file://`).
- **Circular Download Controls & Downloads Screen:** Apple TV / macOS-style circular download buttons on title details, episode rows, and source cards, plus a dedicated **Downloads** screen in the top bar showing active transfers and available offline titles.

## 📡 Offline Indicator (Android TV, Android Phone & macOS)
- **Live Connectivity Detection:** Uses Android `ConnectivityManager` (`NET_CAPABILITY_INTERNET` + `NET_CAPABILITY_VALIDATED`) and macOS `NWPathMonitor` to detect offline state automatically.
- **Platform-Native Indicators:** Displays a non-intrusive `Offline` pill on Android TV, a `You're offline` banner with a one-tap `Downloads` shortcut on Android Phone, and an `Offline` toolbar pill + sidebar status card on macOS.

## 🖥️ macOS Edition, Multi-IPTV & FFmpeg Audio
- **Native macOS App (`DASH-3.0.1-arm64.dmg`):** SwiftUI app powered by `libmpv` and `libtorrent-rasterbar` with Spotlight browsing, source filtering, downloads, Picture-in-Picture, and external player support.
- **Multiple IPTV Playlists & FFmpeg Decoder:** Manage multiple M3U/XMLTV playlists independently (enable/disable, edit, refresh, merge) and decode additional audio formats via bundled `media3-ffmpeg-decoder`.

---

# DASH 2.1.0 — Android Phone Edition

DASH 2.1.0 introduces a dedicated **Android Phone** build (`tv.afterglow.phone`) alongside the existing **Android TV** build (`tv.afterglow`), sharing 100% of the core Stremio, IPTV/XMLTV, Torrent, Room encryption, and Media3 audio/subtitle engine while delivering a touch-first mobile UI.

## 📱 Android Phone UI
- **Portrait Browsing & Floating Pill Navigation:** Top `DASH` brand bar with Search and Settings icons, plus an animated bottom floating pill navigation bar (`Home`, `Movies`, `Series`, `Live`).
- **Swipeable Featured Spotlight & Browse Shelves:** `HorizontalPager` spotlight carousel with dot indicators, `Categories` genre chips, tappable `See all >` shelf headers, and quick-remove `Continue Watching` cards.
- **Mobile Detail, Live TV, Search & Settings:** Expandable plot descriptions, vertical episode rows, provider-tabbed source cards with dedicated `Info` buttons, stacked Live TV EPG cards, inline search/URL fields, and `FlowRow` playlist group classification.
- **Touch Video Player & Docked Mini-Player:** Enters landscape fullscreen automatically (with a `Portrait`/`Landscape` toggle), tap-to-toggle overlay, double-tap seek (`-10s` / `+30s`) and center controls using `REWIND`/`FORWARD` icons, touch scrub `Slider`, scrollable `ModalBottomSheet` pickers for Subtitles (with timing delay & filters), Audio tracks, and Sources, and a docked bottom mini-player bar.

---

# DASH 2.0.16 — Performance & Smoothness Optimization

DASH 2.0.16 delivers major performance optimizations, elimination of UI micro-stutters during D-pad navigation, accelerated subtitle parsing, and thread-safe source caching.

## ⚡ Performance & Smoothness
- **Accelerated Subtitle Search:** Optimized active subtitle cue matching with early termination on sorted cues, reducing full-movie scanning overhead from $O(N)$ to $O(K)$ every 400ms.
- **Instant Live TV Switching:** Pre-indexes live titles on a background worker thread, eliminating Main-thread list scans across large IPTV playlists when switching channels or opening the Live tab.
- **Recomposition & GC Optimization:** Hoisted and remembered static gradients, shapes, and episode metadata across browse shelves, player overlays, and remote buttons to eliminate per-frame allocations during scrolling.
- **Audio Decoder Check Caching:** Cached audio sink decoder capabilities to prevent redundant IPC calls to Android's media server during playback.
- **Thread-Safe Source Caching:** Converted stream cache to a concurrent map to ensure thread safety across parallel add-on queries.
- **Search Resource Cleanup:** Automatically cancels active search network queries upon navigating away to free up CPU and bandwidth.

---

# DASH 2.0.15 — Floating Pill Navigation, Modern Player Icons & Focus Polish

DASH 2.0.15 introduces a floating pill navigation bar, modernizes the player iconography, and polishes D-pad focus behavior across playback and browsing.

## 🧭 Floating Pill Navigation Bar
- **Modern Pill Tab Bar:** Centered translucent dark capsule bar with `Home`, `Movies`, `Series`, and `Live TV` tabs, separated by a subtle divider from dedicated **Search** and **Settings** icon buttons on the right.
- **Smooth Sliding & Scrolling:** The active pill indicator glides smoothly across tabs, and horizontal scrolling centers overflowing items smoothly on narrower viewports.

## ▶️ Player Icons, Pause Focus & Button Shadows
- **Outlined & Rounded Player Icons:** Replaced solid/classical player icons with outlined, rounded-corner Play, Pause, Skip Next, Audio Waveform, Captions, Picture-in-Picture, Expand, and squircle Source Grid icons.
- **Immediate Play/Pause Focus on Pause:** Pausing playback (or opening player controls while paused) now moves D-pad focus straight to the Play/Pause button instead of the last focused overlay control.
- **Dark-Shadow Button Focus:** Removed the dark focus border around circular/pill buttons so focused controls use clean dark elevation shadows while artwork and channel cards keep their light highlight border.

## 📺 Category Navigation Fix
- **Movies & Series Category Tabs:** Fixed `DPAD_DOWN` inside the `Categories` row so pressing Down jumps directly into the movies/shows shelf below (and pressing Up returns to the active category tab).

---

# DASH 2.0.14 — Playback Overhaul, Audio Output & Subtitle Controls, and Category Browsing

DASH 2.0.14 upgrades stream detection and playback reliability, introduces PCM vs. AVR passthrough audio controls and subtitle styling, and refines Android TV browsing, D-pad focus, and episode navigation.

## ▶️ Playback & Stream Detection
- **Extensionless HLS & DASH Sniffing:** Detects `#EXTM3U` playlists and `<MPD>` manifests on extensionless URLs, infers HLS MIME types from add-on stream badges, and forwards per-stream request headers (`behaviorHints.proxyHeaders.request` / `headers`) without overriding the User-Agent unless specified.
- **Next Episode & Live Channel Controls:** Play the next episode directly from the player, switch Live TV channels with current EPG program info, view live torrent peer/seed/download rates while buffering, and preserve playback position when switching sources.
- **Clearer Playback Errors:** Detects HTML error pages returned instead of media streams and surfaces actionable messages for unsupported formats, HTTP errors, and network failures.

## 🔊 Audio Output & Subtitles
- **Audio Output Preference:** Choose **PCM (Volume control)** (default, decodes surround audio to PCM when a device decoder exists so TV remote volume keys stay responsive) or **AVR Passthrough** in **Settings → Advanced**.
- **Rich Audio Track Labels:** Displays channel layouts and codec details (such as `Atmos`, `E-AC3`, `DTS-HD`, `TrueHD`, `Opus`, `FLAC`, and `Vorbis`) in the track picker.
- **Subtitle Styling & Parsing:** Configure external subtitle font size (`Small`, `Medium`, `Large`) and backdrop (`Dark box`, `Soft box`, `No box`) in **Settings → Advanced**, with proper sorting for out-of-order SRT/VTT cues and multi-speaker overlapping lines.

## 📺 Browse, Search & Focus
- **Category Filtering & Grid Views:** Filter Movies and Series by genre categories, open full **Continue Watching** and catalog grids via **See all** cards, and view remaining minutes or watched status on episode cards.
- **Pure Black Theme & Focus Stability:** Updated the splash and browse surfaces to `#000000` and improved D-pad focus restoration across shelves, grids, and confirmation dialogs.

---

# DASH 2.0.10 — Add-on Source Tabs & Manual Source Selection

DASH 2.0.10 reverts automatic source selection to ensure reliable, user-guided playback choices and adds dedicated add-on filter tabs to the source picker grid when multiple add-ons are installed.

## 🗂️ Add-on Filter Tabs in Source Picker
- When multiple streaming add-ons are installed or provide streams, DASH now adds a horizontal tabs bar (`All`, and a tab for each add-on/provider) above the source grid.
- Each tab displays the add-on name alongside a live counter of available sources (e.g. `Torrentio (12)`).
- Selecting any tab filters the source cards instantly, making it fast and easy to compare streams across providers.
- When only a single add-on is present, tabs stay hidden to keep the interface minimal.

## 🎯 Reverted Auto-Pick to Manual Source Selection
- Reverted automatic source resolution when selecting movies or episodes.
- Selecting **Watch** or clicking an episode card now directly opens the source picker grid so you can review resolutions, seed health, and providers before starting playback.
- Automatically selects your preferred default subtitle language on playback start.

---

# DASH 2.0.9 — HTTP Streaming Fix, Search History, Source Caching & Subtitle Selection

DASH 2.0.9 resolves continuous HTTP stream playback freezes, introduces search history with quick clearing, caches discovered sources for instant title loading, and adds default quality (1080p FHD default) and subtitle language preferences that automatically pick and play the best source and subtitles.

## 🐛 HTTP Streaming Playback Fix
- Fixed an issue where progressive HTTP streams would buffer and render seek preview frames but fail to continuously play. Media3 audio track channel mapping and load control thresholds were reconfigured to ensure audio clock progression and seamless video playback across all Android TV audio output configurations (including stereo downmix and passthrough bitstreams).
- Standardized Android TV User-Agent headers, enabled SSL redirect following, and wrapped data sources in `DefaultDataSource` with OkHttp fallback.

## 🔍 Search History & Quick Searches
- Added a "Recent searches" section on the Search screen when the search bar is idle.
- Added a "Clear history" button to remove search history in one click.
- Selecting any recent search chip immediately executes the search.

## ⚡ Source Caching & Instant Playback
- Discovered streaming and torrent sources are now cached in memory with a 30-minute TTL, eliminating duplicate network queries when navigating titles or switching episodes.
- Selecting "Try again" in the source picker automatically bypasses cache to force a fresh search.

## ⚙️ Default Player Settings & Auto Source/Subtitle Selection
- **Default Playback Quality:** Configurable in Settings > Advanced (defaults to `1080p (FHD)`, with `4K (UHD)` and `720p (HD)` options).
- **Default Subtitle Language:** Configurable in Settings > Advanced (defaults to `English`, with `Spanish`, `French`, `German`, `Arabic`, and `Off`).
- Selecting an episode or title automatically resolves the best source matching your chosen quality and starts playback directly.
- Matching subtitles (both embedded container tracks and external add-on subtitles) are automatically enabled on playback start.
- Added a dedicated "Choose a source" action button on title details for manual source selection when desired.

---

# DASH 2.0.8 — Add-on Management, Daily Catalog Refresh & Player Controls

DASH 2.0.8 simplifies add-on configuration with in-app edit and enable/disable controls, automates daily catalog updates, displays source URLs by default, and adds a dedicated close button to exit playback cleanly.

## 🔌 Add-on Management & Simplified Setup

- **Renamed to "Add-ons":** Cleaned up labels across Settings, movie/series details, and the dashboard.
- **Enable / Disable Add-ons:** Toggle add-ons on or off without deleting them. Disabled add-ons automatically hide their catalogs from Browse and Search, and bypass stream and subtitle lookups.
- **Edit Add-ons:** Easily update an add-on’s manifest URL or HTTP security settings in place.
- **Always-Visible URLs:** Removed the manual "Show/Hide URL" toggles in both Add-ons and IPTV settings; URLs now display directly for hassle-free editing.

## 🔄 Daily Catalog Refresh

- Catalogs for active add-ons now automatically refresh in the background once every 24 hours.
- A background maintenance loop checks hourly to ensure catalogs remain fresh if the TV remains powered on.

## 🛑 Player Exit & Controls

- Replaced the upper back button in both the player overlay and preparation screen with a direct **Close** button (`TvGlyph.CLOSE`) that exits playback immediately (applies to movies, series, and Live TV).
- Added a one-click **Close playback** button to the top navigation bar when playback is minimized, making it easy to exit playback from any screen.

---

# DASH 2.0.7 — Live TV Seeking, 400 MB Cache & Performance Overhaul

DASH 2.0.7 adds an interactive Live TV timeline, expands the persistent torrent cache, and improves search, artwork loading, and playback.

## 📺 Live TV Rewind & Progress

- Live streams with a seekable window now have an interactive timeline.
- The player shows how far behind the live edge you are, for example `-0:25`, and displays `● LIVE` when you’re caught up.
- D-pad scrubbing stays within the available window and stops at the live edge.
- Select **Ahead to Live** to return to the live edge in one click.

## ⚡ Performance & Streaming Improvements

- Increased the persistent torrent cache from 256 MB to 400 MB.
- Added a 64 MB disk cache for posters and backdrops, so previously loaded artwork can appear faster while browsing.
- Debounced search by 180 ms and kept results visible while the next query loads to reduce flicker.
- Moved torrent cache eviction tracking into memory to reduce disk work during playback.
- Enabled decoder fallback and requested a larger Android heap to improve resilience on demanding streams, including 4K video.
- Streamlined electronic program guide parsing and ID hashing for M3U imports.

## 🐛 Bug Fixes from 2.0.6

- Fixed the 30-second rewind button on seekable HLS live streams.
- Kept D-pad focus in Continue Watching after removing a card.
- Hid the All, Movies, Series, and Channels search filters when the query is empty.
- Fixed the torrent source details dialog closing immediately after a long press.
