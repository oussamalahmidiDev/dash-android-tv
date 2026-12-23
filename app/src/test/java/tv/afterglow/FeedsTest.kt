package tv.afterglow

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class FeedsTest {
    private val base = "https://example.test/a/lineup.m3u".toHttpUrl()

    @Test fun importsQuotedAttributesAndRelativeStreams() {
        val entries = parseM3u(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="news-1" tvg-logo="logo.png" group-title="News, Local",Channel, One
            /live/one.m3u8
            #EXTINF:-1 tvg-name="Second channel"
            #EXTGRP:Other
            second?output=ts
            #EXTINF:-1,Invalid
            ftp://example.test/unsupported
            """.trimIndent().reader(), base
        )
        assertEquals(2, entries.size)
        assertEquals("Channel, One", entries[0].title)
        assertEquals("News, Local", entries[0].group)
        assertEquals("news-1", entries[0].channelId)
        assertEquals("https://example.test/a/logo.png", entries[0].image)
        assertEquals("https://example.test/live/one.m3u8", entries[0].url)
        assertEquals("application/x-mpegURL", entries[0].mime)
        assertEquals("Other", entries[1].group)
        assertEquals("video/mp2t", entries[1].mime)
    }

    @Test fun classifiesEpisodesAndKeepsUnnumberedSeriesPlayable() {
        val entries = listOf(
            FeedEntry("ep2", "North Star S02E02 Drift", "", "TV"),
            FeedEntry("ep1", "North Star S01E01", "", "TV"),
            FeedEntry("extra", "Behind the scenes", "", "TV"),
            FeedEntry("movie", "A film", "", "Movies"),
            FeedEntry("live", "News", "", "General"),
            FeedEntry("hidden", "Hidden", "", "Hidden")
        )
        val titles = playlistTitles(Playlist("https://example.test",
            groups = mapOf("TV" to Kind.SERIES, "Movies" to Kind.MOVIE, "Hidden" to Kind.HIDDEN)), entries)
        assertEquals(setOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES), titles.map(Title::kind).toSet())
        assertEquals(listOf("ep1", "ep2"), titles.first { it.name == "North Star" }.episodes.map(Episode::id))
        assertEquals("extra", titles.first { it.name == "Behind the scenes" }.episodes.single().id)
        assertEquals(4, titles.size)
    }

    @Test fun readsGzippedXmltvWithOffsetsAndFiltersToMatchedChannels() {
        val now = Instant.parse("2026-11-09T12:30:00Z").toEpochMilli()
        val xml = """
            <?xml version="1.0"?>
            <!DOCTYPE tv SYSTEM "https://example.test/xmltv.dtd">
            <tv>
              <programme channel="known" start="20261109130000 +0100" stop="20261109140000 +0100">
                <title>News &amp; weather</title><desc>Summary</desc>
              </programme>
              <programme channel="unknown" start="20261109130000 +0100" stop="20261109140000 +0100">
                <title>Do not match</title>
              </programme>
              <programme channel="known" start="bad" stop="20261109140000 +0100"><title>Invalid</title></programme>
            </tv>
        """.trimIndent()
        val compressed = ByteArrayOutputStream().also { bytes ->
            GZIPOutputStream(bytes).use { it.write(xml.toByteArray()) }
        }.toByteArray()
        val guide = openFeed(compressed.inputStream(), 4096).use { parseXmltv(it, setOf("known"), now) }
        assertEquals("News & weather", guide.single().title)
        assertEquals(Instant.parse("2026-11-09T12:00:00Z").toEpochMilli(), guide.single().start)
    }

    @Test fun rejectsInvalidFeedsAndOversizedInput() {
        assertThrows(FeedError::class.java) { parseM3u("<html>".reader(), base) }
        assertThrows(FeedError::class.java) { parseM3u("#EXTM3U\n#EXT-X-ENDLIST".reader(), base) }
        assertThrows(FeedError::class.java) { parseXmltv("<broken/>".byteInputStream(), emptySet()) }
        assertThrows(FeedError::class.java) { openFeed("too long".byteInputStream(), 4).readBytes() }
    }

    @Test fun matchesOnlyAdvertisedResourceTypesAndIdPrefixes() {
        val addon = Addon("https://example.test/manifest.json", "Fixture", false, listOf("movie"),
            listOf("tt"), listOf(Resource("meta"), Resource("stream", listOf("series"), listOf("test:"))),
            emptyList())
        assertTrue(addon.supports("meta", "movie", "tt123"))
        assertFalse(addon.supports("meta", "movie", "other123"))
        assertTrue(addon.supports("stream", "series", "test:1:2"))
        assertFalse(addon.supports("stream", "movie", "tt123"))
    }

    @Test fun disabledAddonBypassesSupportedResources() {
        val addon = Addon("https://example.test/manifest.json", "Fixture", false, listOf("movie"),
            listOf("tt"), listOf(Resource("meta"), Resource("stream", listOf("series"), listOf("test:"))),
            emptyList(), enabled = false)
        assertFalse(addon.supports("meta", "movie", "tt123"))
        assertFalse(addon.supports("stream", "series", "test:1:2"))

        val enabled = addon.copy(enabled = true)
        assertTrue(enabled.supports("meta", "movie", "tt123"))
        assertTrue(enabled.supports("stream", "series", "test:1:2"))
    }

    @Test fun browseShelvesFiltersDisabledAddonCatalogs() {
        val enabledShelf = Shelf("addon1/movie/top", "Top Movies", Kind.MOVIE, listOf(Title("t1", Kind.MOVIE, "Movie 1")))
        val disabledShelf = Shelf("addon2/movie/trending", "Trending Movies", Kind.MOVIE, listOf(Title("t2", Kind.MOVIE, "Movie 2")))
        val disabledKeys = setOf("addon2")
        val shelves = browseShelves(listOf(enabledShelf, disabledShelf), emptyList(), disabledKeys)
        assertTrue(shelves.any { it.id == "addon1/movie/top" })
        assertFalse(shelves.any { it.id == "addon2/movie/trending" })
    }

    @Test fun parsesM3uHttpHeadersFromExtinfExtvlcoptAndPipeSuffix() {
        val entries = parseM3u(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="2MMonde.ma@SD" http-referrer="http://www.radio2m.ma/" http-user-agent="AttrAgent/1.0" group-title="General",2M Monde
            #EXTVLCOPT:http-user-agent=Mozilla/5.0 Firefox/134.0
            #EXTVLCOPT:http-origin=https://snrtlive.ma
            https://cdn.example.test/2m_monde.m3u8
            #EXTINF:-1 tvg-id="AlAoula.ma@HD" group-title="Morocco",Al Aoula HD
            https://cdn.example.test/al_aoula.m3u8|Referer=https%3A%2F%2Fsnrtlive.ma%2F&User-Agent=CustomPlayer%2F2.0
            """.trimIndent().reader(), base
        )
        assertEquals(2, entries.size)
        assertEquals("http://www.radio2m.ma/", entries[0].headers["Referer"])
        assertEquals("Mozilla/5.0 Firefox/134.0", entries[0].headers["User-Agent"])
        assertEquals("https://snrtlive.ma", entries[0].headers["Origin"])
        assertEquals("https://cdn.example.test/al_aoula.m3u8", entries[1].url)
        assertEquals("application/x-mpegURL", entries[1].mime)
        assertEquals("https://snrtlive.ma/", entries[1].headers["Referer"])
        assertEquals("CustomPlayer/2.0", entries[1].headers["User-Agent"])
    }

    @Test fun mergesMultiplePlaylistsWithPerPlaylistHttpToggleAndDeduplication() {
        val p1 = Playlist("https://iptv-org.github.io/iptv/index.m3u", allowHttp = false, enabled = true)
        val p2 = Playlist("https://custom.example/morocco.m3u", allowHttp = true, enabled = true)
        val p3 = Playlist("https://disabled.example/extra.m3u", allowHttp = true, enabled = false)
        val sharedOld = FeedEntry("shared-id", "2M", "https://old.example/2m.m3u8", "General", "2M.ma")
        val sharedNew = FeedEntry("shared-id", "2M", "http://new.example/2m.m3u8", "General", "2M.ma",
            headers = mapOf("Referer" to "https://2m.ma/"))
        val alAoula = FeedEntry("alaoula-id", "Al Aoula", "http://snrt.example/alaoula.m3u8", "Morocco", "AlAoula.ma")
        val disabledEntry = FeedEntry("disabled-id", "Hidden Feed", "http://off.example/live.m3u8", "General")

        val prog1 = Program("2M.ma", 2000L, 3000L, "Evening News")
        val prog2 = Program("AlAoula.ma", 1000L, 2000L, "Morning Show")

        val local = LocalLibrary(
            feeds = listOf(
                ImportedPlaylist(p1, listOf(sharedOld), listOf(prog1)),
                ImportedPlaylist(p2, listOf(sharedNew, alAoula), listOf(prog2)),
                ImportedPlaylist(p3, listOf(disabledEntry), emptyList())
            ),
            groups = mapOf("Morocco" to Kind.LIVE)
        )

        assertEquals(2, local.entries.size)
        assertEquals(listOf("shared-id", "alaoula-id"), local.entries.map(FeedEntry::id))
        assertEquals("http://new.example/2m.m3u8", local.entryIndex["shared-id"]?.url)
        assertEquals("https://2m.ma/", local.entryIndex["shared-id"]?.headers?.get("Referer"))
        assertTrue(local.allowHttpFor("shared-id"))
        assertTrue(local.allowHttpFor("alaoula-id"))
        assertFalse(local.allowHttpFor("unknown"))
        assertNull(local.entryIndex["disabled-id"])
        assertEquals(listOf(prog2, prog1), local.guide)
        assertEquals(2, local.liveTitles.size)
        assertEquals("IPTV.org", p1.displayName)
        assertEquals("morocco.m3u · custom.example", p2.displayName)
    }
}
