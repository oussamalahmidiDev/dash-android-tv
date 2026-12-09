package tv.afterglow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSelectionTest {

    @Test
    fun picksExactMatchingQualityFirst() {
        val s720 = Source("Addon1", "720p stream", url = "http://example.com/720.mp4")
        val s1080 = Source("Addon1", "1080p stream", url = "http://example.com/1080.mp4")
        val s4k = Source("Addon1", "4K stream", url = "http://example.com/4k.mp4")

        val sources = listOf(s720, s4k, s1080)
        val best = pickBestSource(sources, preferredQuality = "1080p", p2p = true)

        assertNotNull(best)
        assertEquals(s1080, best)
    }

    @Test
    fun prefersDirectStreamOverTorrent() {
        val sTorrent1080 = Source("Addon1", "1080p torrent", magnet = "magnet:?xt=urn:btih:123", seeds = 100)
        val sDirect1080 = Source("Addon1", "1080p direct", url = "http://example.com/1080.mp4")

        val best = pickBestSource(listOf(sTorrent1080, sDirect1080), preferredQuality = "1080p", p2p = true)
        assertEquals(sDirect1080, best)
    }

    @Test
    fun ignoresTorrentsWhenP2pDisabled() {
        val sTorrent1080 = Source("Addon1", "1080p torrent", magnet = "magnet:?xt=urn:btih:123", seeds = 100)
        val sDirect720 = Source("Addon1", "720p direct", url = "http://example.com/720.mp4")

        val best = pickBestSource(listOf(sTorrent1080, sDirect720), preferredQuality = "1080p", p2p = false)
        assertEquals(sDirect720, best)

        val bestOnlyTorrent = pickBestSource(listOf(sTorrent1080), preferredQuality = "1080p", p2p = false)
        assertNull(bestOnlyTorrent)
    }

    @Test
    fun picksHigherSeedsForTorrentsWhenQualityEqual() {
        val lowSeed = Source("Addon1", "1080p torrent", magnet = "magnet:?xt=urn:btih:111", seeds = 5)
        val highSeed = Source("Addon1", "1080p torrent", magnet = "magnet:?xt=urn:btih:222", seeds = 50)

        val best = pickBestSource(listOf(lowSeed, highSeed), preferredQuality = "1080p", p2p = true)
        assertEquals(highSeed, best)
    }

    @Test
    fun fallsBackToClosestQualityWhenPreferredUnavailable() {
        val s480 = Source("Addon1", "480p stream", url = "http://example.com/480.mp4")
        val s720 = Source("Addon1", "720p stream", url = "http://example.com/720.mp4")

        val best = pickBestSource(listOf(s480, s720), preferredQuality = "1080p", p2p = true)
        assertEquals(s720, best)
    }

    @Test
    fun prioritizes4kWhenPreferred() {
        val s1080 = Source("Addon1", "1080p stream", url = "http://example.com/1080.mp4")
        val s4k = Source("Addon1", "2160p 4K stream", url = "http://example.com/4k.mp4")

        val best = pickBestSource(listOf(s1080, s4k), preferredQuality = "4K", p2p = true)
        assertEquals(s4k, best)
    }

    @Test
    fun filtersSourcesByProviderTab() {
        val sTorrentio = Source("Torrentio", "1080p stream", url = "http://example.com/1.mp4")
        val sMediaFusion = Source("MediaFusion", "4K stream", url = "http://example.com/2.mp4")
        val sCyberflix = Source("Cyberflix", "720p stream", url = "http://example.com/3.mp4")

        val allSources = listOf(sTorrentio, sMediaFusion, sCyberflix)

        val providers = allSources.map { it.provider }.filter { it.isNotBlank() }.distinct()
        assertEquals(listOf("Torrentio", "MediaFusion", "Cyberflix"), providers)

        val torrentioOnly = allSources.filter { it.provider.equals("Torrentio", ignoreCase = true) }
        assertEquals(listOf(sTorrentio), torrentioOnly)

        val mediaFusionOnly = allSources.filter { it.provider.equals("MediaFusion", ignoreCase = true) }
        assertEquals(listOf(sMediaFusion), mediaFusionOnly)

        val unknown = allSources.filter { it.provider.equals("NonExistent", ignoreCase = true) }
        assertEquals(emptyList<Source>(), unknown)
    }

    @Test
    fun showsTabsOnlyWhenMultipleAddonsOrProvidersExist() {
        val streamAddons = listOf("Torrentio", "MediaFusion")
        val discovered = listOf("Torrentio")
        val combinedTabs = (streamAddons + discovered).distinct()
        assertEquals(2, combinedTabs.size)

        val singleAddon = listOf("Torrentio")
        val singleCombined = (singleAddon + discovered).distinct()
        assertEquals(1, singleCombined.size)
    }

    @Test
    fun parsesTorrentioAndPenguSourceMetadata() {
        val torrentio = Source(
            provider = "Torrentio",
            label = "Torrentio · 1080p",
            magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
            description = "Succession.S01E01.1080p.BluRay.x264.mkv\n👤 142 💾 4.15 GB ⚙️ RARBG"
        )
        assertEquals(142, torrentio.seedCount())
        assertEquals("4.15 GB", torrentio.fileSize())
        assertEquals("RARBG", torrentio.originName())
        assertFalse(torrentio.hasSubtitles())

        val penguSubs = Source(
            provider = "PenguPlay",
            label = "PenguPlay · 1080p • VidLink",
            url = "https://pengu.uk/play/abc?psig=1",
            subtitles = listOf(Subtitle("https://example.com/en.srt", "en")),
            description = "📡 Succession S01E01 | 🎞️ 1080p • MP4 | 🛰️ Source: VidLink | 💾 1.18 GB"
        )
        assertEquals("1.18 GB", penguSubs.fileSize())
        assertEquals("VidLink", penguSubs.originName())
        assertTrue(penguSubs.hasSubtitles())

        val penguVidy = Source(
            provider = "PenguPlay",
            label = "PenguPlay · Auto • Vidy · Reno",
            url = "https://pengu.uk/play/xyz?psig=1",
            description = "📡 Succession S01E01 | 🎞️ HLS | 🛰️ Source: Vidy · Reno | 📝 Subtitles: English, French"
        )
        assertEquals("Vidy · Reno", penguVidy.originName())
        assertTrue(penguVidy.hasSubtitles())
    }

    @Test
    fun matchesLastUsedSourceAcrossRefreshedUrlsAndMagnets() {
        val savedMagnet = Source(
            provider = "Torrentio",
            label = "Torrentio · 1080p",
            magnet = "magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01&tr=http://a",
            fileIndex = 2
        )
        val freshMagnet = savedMagnet.copy(
            magnet = "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01&tr=http://b"
        )
        assertTrue(freshMagnet.matchesSavedSource(savedMagnet))
        assertFalse(freshMagnet.copy(fileIndex = 3).matchesSavedSource(savedMagnet))

        val savedPengu = Source(
            provider = "PenguPlay",
            label = "PenguPlay · 1080p • VidLink",
            url = "https://pengu.uk/play/old?psig=111",
            description = "🛰️ Source: VidLink | 💾 1.18 GB"
        )
        val refreshedPengu = savedPengu.copy(url = "https://pengu.uk/play/new?psig=222")
        assertTrue(refreshedPengu.matchesSavedSource(savedPengu))
        assertFalse(refreshedPengu.copy(label = "PenguPlay · 720p • VidLink").matchesSavedSource(savedPengu))
    }

    @Test
    fun filtersAndSortsSourcesByQualityCcSeedsAndSize() {
        val s4k = Source("Torrentio", "Torrentio · 4K", magnet = "magnet:?xt=urn:btih:1", description = "👤 40 💾 12.5 GB ⚙️ RARBG")
        val s1080Cc = Source(
            "PenguPlay", "PenguPlay · 1080p", url = "https://example.com/1",
            subtitles = listOf(Subtitle("https://example.com/en.srt", "en")),
            description = "🛰️ Source: VidLink | 💾 1.8 GB"
        )
        val s1080HighSeeds = Source("Torrentio", "Torrentio · 1080p", magnet = "magnet:?xt=urn:btih:2", description = "👤 320 💾 4.2 GB ⚙️ 1337x")
        val all = listOf(s4k, s1080Cc, s1080HighSeeds)

        assertEquals(listOf(s1080Cc, s1080HighSeeds), filterAndSortSources(all, qualityFilter = "1080p"))
        assertEquals(listOf(s1080Cc), filterAndSortSources(all, ccOnly = true))
        assertEquals(listOf(s1080HighSeeds, s4k, s1080Cc), filterAndSortSources(all, sortMode = SourceSortMode.SEEDS))
        assertEquals(listOf(s4k, s1080HighSeeds, s1080Cc), filterAndSortSources(all, sortMode = SourceSortMode.SIZE))
    }
}
