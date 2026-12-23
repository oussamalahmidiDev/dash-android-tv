import DashCore
import Foundation
import XCTest
import zlib

final class DashCoreTests: XCTestCase {
    func testParseM3UAndPlaylistSeriesGrouping() throws {
        let m3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="ch1" tvg-logo="https://cdn.example/logo.png" group-title="News",World News HD
        https://stream.example/news.m3u8
        #EXTINF:-1 group-title="Shows",Harbor S01E02 The Storm
        https://stream.example/harbor-s01e02.mp4
        #EXTINF:-1 group-title="Shows",Harbor S01E01 Pilot
        https://stream.example/harbor-s01e01.mp4
        #EXTINF:-1 group-title="HiddenGroup",Secret Channel
        https://stream.example/secret.ts
        """
        let baseURL = URL(string: "https://provider.example/index.m3u")!
        let entries = try parseM3U(m3u, baseURL: baseURL)
        XCTAssertEqual(entries.count, 4)
        XCTAssertEqual(entries[0].mime, "application/x-mpegURL")
        XCTAssertEqual(entries[1].mime, "video/mp4")

        let playlist = Playlist(
            url: baseURL.absoluteString,
            groups: [
                "News": .live,
                "Shows": .series,
                "HiddenGroup": .hidden
            ]
        )
        let titles = playlistTitles(source: playlist, entries: entries)
        XCTAssertEqual(titles.count, 2) // 1 live channel + 1 grouped series (Hidden excluded)

        let series = try XCTUnwrap(titles.first(where: { $0.kind == .series }))
        XCTAssertEqual(series.name, "Harbor")
        XCTAssertEqual(series.episodes.count, 2)
        XCTAssertEqual(series.episodes[0].number, 1)
        XCTAssertEqual(series.episodes[0].name, "Pilot")
        XCTAssertEqual(series.episodes[1].number, 2)
        XCTAssertEqual(series.episodes[1].name, "The Storm")
    }

    func testParseXMLTVAndTimestamp() throws {
        let ts = try XCTUnwrap(parseXmltvTimestamp("20261219120000 +0000"))
        let xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <programme start="20261219110000 +0000" stop="20261219130000 +0000" channel="ch1">
            <title>Midday Report</title>
          </programme>
          <programme start="20261219110000 +0000" stop="20261219130000 +0000" channel="other">
            <title>Ignored Channel</title>
          </programme>
        </tv>
        """
        let programs = try parseXMLTV(data: Data(xml.utf8), channels: ["ch1"], nowMs: ts)
        XCTAssertEqual(programs.count, 1)
        XCTAssertEqual(programs[0].title, "Midday Report")
        XCTAssertEqual(programs[0].channel, "ch1")
    }

    func testSubtitleParsingAndOverlappingCues() {
        let srt = """
        2
        00:00:05,000 --> 00:00:08,000
        Second line

        1
        00:00:01,500 --> 00:00:06,000
        <i>First</i> &amp; bright
        """
        let cues = parseSubtitles(srt)
        XCTAssertEqual(cues.count, 2)
        XCTAssertEqual(cues[0].startMs, 1_500)
        XCTAssertEqual(cues[0].text, "First & bright")
        XCTAssertEqual(activeSubtitleText(cues: cues, targetMs: 2_000), "First & bright")
        XCTAssertEqual(activeSubtitleText(cues: cues, targetMs: 5_500), "First & bright\nSecond line")
        XCTAssertNil(activeSubtitleText(cues: cues, targetMs: 9_000))
    }

    func testSourceMetadataFilteringAndBestPick() {
        let s1 = Source(provider: "Torrentio", label: "4K HDR", magnet: "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", description: "👤 120 💾 18.4 GB ⚙️ RARBG 📝 Subtitles")
        let s2 = Source(provider: "Torrentio", label: "1080p", url: "https://cdn.example/movie.mp4", description: "👤 45 💾 2.1 GB")
        let s3 = Source(provider: "Other", label: "720p", url: "https://cdn.example/movie720.mp4", description: "💾 900 MB")

        XCTAssertEqual(s1.qualityLabel, "4K")
        XCTAssertEqual(s1.seedCount, 120)
        XCTAssertEqual(s1.fileSizeText, "18.4 GB")
        XCTAssertEqual(s1.originName, "RARBG")
        XCTAssertTrue(s1.hasSubtitlesHint)
        XCTAssertEqual(s1.extraLabelTags, "4K HDR")

        let torrentio = Source(
            provider: "Torrentio",
            label: "Torrentio · 1080p",
            magnet: "magnet:?xt=urn:btih:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            description: "You.Can.See.Everything.2026.1080p.WEBRip.10Bit.DDP5.1.x265-NeoNoir\n👤 9912 💾 2.16 GB ⚙️ 1337x"
        )
        XCTAssertEqual(torrentio.cleanedReleaseTitle, "You.Can.See.Everything.2026.1080p.WEBRip.10Bit.DDP5.1.x265-NeoNoir")
        XCTAssertEqual(torrentio.extraLabelTags, "")

        let ccFiltered = filterAndSortSources([s1, s2, s3], ccOnly: true)
        XCTAssertEqual(ccFiltered.map(\.label), ["4K HDR"])

        let bySize = filterAndSortSources([s1, s2, s3], sortMode: .size)
        XCTAssertEqual(bySize.map(\.label), ["4K HDR", "1080p", "720p"])

        let bestDirect = pickBestSource([s1, s2, s3], preferredQuality: "1080p", p2p: false)
        XCTAssertEqual(bestDirect?.label, "1080p")

        let best4K = pickBestSource([s1, s2, s3], preferredQuality: "4K", p2p: true)
        XCTAssertEqual(best4K?.label, "4K HDR")
    }

    func testResumeWatchedAndContinueWatching() {
        let title = Title(id: "tt1234567", kind: .movie, name: "Interstellar")
        let inProgress = Resume(title: title, episode: nil, position: 600_000, updated: 100, duration: 7_200_000)
        let almostDone = Resume(title: title, episode: nil, position: 7_160_000, updated: 200, duration: 7_200_000)

        XCTAssertTrue(inProgress.canResume)
        XCTAssertFalse(inProgress.isWatched)
        XCTAssertTrue(almostDone.isWatched)
        XCTAssertFalse(almostDone.canResume)
        XCTAssertEqual(latestResumes([inProgress]).count, 1)
        XCTAssertEqual(latestResumes([inProgress, almostDone]).count, 0)
    }

    func testTitleSubtitleNormalizationAndImdbMatching() {
        XCTAssertEqual(cleanTitleForSubtitleLookup("|FR| Dune Part Two 2024 1080p WEB-DL x265"), "Dune Part Two")
        XCTAssertEqual(scoreTitleLooseMatch("Dune: Part Two", "Dune Part Two"), 100)
        XCTAssertTrue(languagesMatch("eng", "English"))
        XCTAssertTrue(languagesMatch("fra", "Français"))

        let namedEp = Episode(id: "tt0903747:1:3", name: "...And the Bag's in the River", season: 1, number: 3)
        let genericEp = Episode(id: "tt31806037:1:3", name: "Episode 3", season: 1, number: 3)
        XCTAssertEqual(episodeDisplayLine(namedEp), "S1, E3 · ...And the Bag's in the River")
        XCTAssertEqual(episodeDisplayLine(genericEp), "S1, E3")
    }

    func testDashStoreRoundTrip() async throws {
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("dash-test-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = DashStore(directoryURL: tempDir)
        var state = SavedLibraryState()
        state.setupCompleted = true
        state.defaultQuality = "4K"
        state.appearance = .dark
        state.favorites = [Title(id: "tt0133093", kind: .movie, name: "The Matrix")]
        try await store.save(state)

        let loaded = await store.load()
        XCTAssertEqual(loaded.setupCompleted, true)
        XCTAssertEqual(loaded.defaultQuality, "4K")
        XCTAssertEqual(loaded.appearance, .dark)
        XCTAssertEqual(loaded.favorites.first?.name, "The Matrix")
    }

    func testParseM3UHeadersFromExtinfExtvlcoptAndPipe() throws {
        let m3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="2MMonde.ma@SD" http-referrer="http://www.radio2m.ma/" http-user-agent="AttrAgent/1.0" group-title="General",2M Monde
        #EXTVLCOPT:http-user-agent=Mozilla/5.0 Firefox/134.0
        #EXTVLCOPT:http-origin=https://snrtlive.ma
        https://cdn.example/2m_monde.m3u8
        #EXTINF:-1 tvg-id="AlAoula.ma@HD" group-title="Morocco",Al Aoula HD
        https://cdn.example/al_aoula.m3u8|Referer=https%3A%2F%2Fsnrtlive.ma%2F&User-Agent=CustomPlayer%2F2.0
        """
        let baseURL = URL(string: "https://provider.example/index.m3u")!
        let entries = try parseM3U(m3u, baseURL: baseURL)
        XCTAssertEqual(entries.count, 2)
        XCTAssertEqual(entries[0].headers["Referer"], "http://www.radio2m.ma/")
        XCTAssertEqual(entries[0].headers["User-Agent"], "Mozilla/5.0 Firefox/134.0")
        XCTAssertEqual(entries[0].headers["Origin"], "https://snrtlive.ma")
        XCTAssertEqual(entries[1].url, "https://cdn.example/al_aoula.m3u8")
        XCTAssertEqual(entries[1].mime, "application/x-mpegURL")
        XCTAssertEqual(entries[1].headers["Referer"], "https://snrtlive.ma/")
        XCTAssertEqual(entries[1].headers["User-Agent"], "CustomPlayer/2.0")
    }

    func testMultiPlaylistMergeAndLegacyLocalLibraryMigration() throws {
        let p1 = Playlist(url: starterIptvURL, allowHttp: false, enabled: true)
        let p2 = Playlist(url: "https://custom.example/morocco.m3u", allowHttp: true, enabled: true)
        let p3 = Playlist(url: "https://disabled.example/off.m3u", allowHttp: true, enabled: false)
        let sharedOld = FeedEntry(id: "shared-id", title: "2M", url: "https://old.example/2m.m3u8", group: "General", channelId: "2M.ma")
        let sharedNew = FeedEntry(id: "shared-id", title: "2M", url: "http://new.example/2m.m3u8", group: "General", channelId: "2M.ma", headers: ["Referer": "https://2m.ma/"])
        let alAoula = FeedEntry(id: "alaoula-id", title: "Al Aoula", url: "http://snrt.example/alaoula.m3u8", group: "Morocco", channelId: "AlAoula.ma")
        let disabledEntry = FeedEntry(id: "off-id", title: "Off", url: "http://off.example/live.m3u8", group: "General")

        let prog1 = Program(channel: "2M.ma", start: 2000, end: 3000, title: "Evening News")
        let prog2 = Program(channel: "AlAoula.ma", start: 1000, end: 2000, title: "Morning Show")

        let local = LocalLibrary(
            feeds: [
                ImportedPlaylist(playlist: p1, entries: [sharedOld], guide: [prog1]),
                ImportedPlaylist(playlist: p2, entries: [sharedNew, alAoula], guide: [prog2]),
                ImportedPlaylist(playlist: p3, entries: [disabledEntry], guide: [])
            ],
            groups: ["Morocco": .live]
        )

        XCTAssertEqual(local.entries.map(\.id), ["shared-id", "alaoula-id"])
        XCTAssertEqual(local.entryIndex["shared-id"]?.url, "http://new.example/2m.m3u8")
        XCTAssertEqual(local.entryIndex["shared-id"]?.headers["Referer"], "https://2m.ma/")
        XCTAssertTrue(local.allowHttp(for: "shared-id"))
        XCTAssertTrue(local.allowHttp(for: "alaoula-id"))
        XCTAssertNil(local.entryIndex["off-id"])
        XCTAssertEqual(local.guide, [prog2, prog1])
        XCTAssertEqual(p1.displayName, "IPTV.org")
        XCTAssertEqual(p2.displayName, "morocco.m3u · custom.example")

        // Verify legacy single-playlist JSON migrates cleanly
        let legacyJSON = """
        {
          "playlist": {
            "url": "https://iptv-org.github.io/iptv/index.m3u",
            "guide": "",
            "allowHttp": true,
            "groups": { "Movies": "MOVIE" }
          },
          "entries": [
            {
              "id": "e1",
              "title": "Al Maghribia",
              "url": "http://185.9.2.18/chid_205/index.m3u8",
              "group": "General",
              "channelId": "AlMaghribia.ma@SD",
              "image": ""
            }
          ],
          "guide": []
        }
        """
        let migrated = try JSONDecoder().decode(LocalLibrary.self, from: Data(legacyJSON.utf8))
        XCTAssertEqual(migrated.feeds.count, 1)
        XCTAssertEqual(migrated.feeds[0].playlist.url, starterIptvURL)
        XCTAssertTrue(migrated.feeds[0].playlist.enabled)
        XCTAssertEqual(migrated.groups["Movies"], .movie)
        XCTAssertEqual(migrated.entries.count, 1)
        XCTAssertEqual(migrated.entries[0].headers, [:])
    }
}
