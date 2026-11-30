package tv.afterglow

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackSubtitlesTest {
    @Test
    fun sortsOutOfOrderCuesAndRendersOverlappingLines() {
        val srt = """
            2
            00:00:02,000 --> 00:00:05,000
            Second speaker

            1
            00:00:01,000 --> 00:00:04,000
            First speaker
        """.trimIndent()

        val cues = parseSubtitles(srt)
        assertEquals(2, cues.size)
        assertEquals("First speaker", cues[0].text)
        assertEquals("Second speaker", cues[1].text)

        assertEquals("First speaker", activeSubtitleText(cues, 1500L))
        assertEquals("First speaker\nSecond speaker", activeSubtitleText(cues, 3000L))
        assertEquals("Second speaker", activeSubtitleText(cues, 4500L))
        assertNull(activeSubtitleText(cues, 6000L))
    }

    @Test
    fun sniffsExtensionlessHlsAndDashStreams() {
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            sniffStreamMimeType("/proxy/stream", "text/plain; charset=utf-8", "#EXTM3U\n#EXT-X-VERSION:3")
        )
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            sniffStreamMimeType("/proxy/stream", "application/octet-stream", "<?xml version=\"1.0\"?><MPD>")
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            sniffStreamMimeType("/cdn/master.m3u8", null, null)
        )
        assertNull(sniffStreamMimeType("/cdn/video", "video/mp4", "\u0000\u0000\u0000\u0018ftypmp42"))
    }

    @Test
    fun extractsAndFiltersBrowseCategories() {
        val t1 = Title("1", Kind.MOVIE, "Movie 1", genre = "Action", genres = listOf("Action", "Sci-Fi"))
        val t2 = Title("2", Kind.MOVIE, "Movie 2", genre = "Action", genres = listOf("Action", "Drama"))
        val t3 = Title("3", Kind.MOVIE, "Movie 3", genre = "Comedy")
        val shelves = listOf(
            Shelf("s1", "Popular", Kind.MOVIE, listOf(t1, t2)),
            Shelf("s2", "Featured", Kind.MOVIE, listOf(t1, t3))
        )

        val categories = extractBrowseCategories(shelves)
        assertEquals("Action", categories.first())
        assertEquals(listOf("Action", "Comedy", "Drama", "Sci-Fi"), categories)
        assertEquals(listOf(t1, t2), filterTitlesByCategory(shelves, "Action"))
        assertEquals(listOf(t1), filterTitlesByCategory(shelves, "sci-fi"))
    }
}
