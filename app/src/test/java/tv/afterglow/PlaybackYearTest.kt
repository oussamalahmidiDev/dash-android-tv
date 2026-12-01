package tv.afterglow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackYearTest {
    private val source = Source("Test", "1080p", url = "https://example.com/video.mp4")

    @Test
    fun extractYearParsesIsoDatesAndPlainYears() {
        assertEquals("2010", extractYear("2010-07-25T00:00:00.000Z"))
        assertEquals("2012", extractYear("2012-01-01"))
        assertEquals("1999", extractYear("1999"))
        assertEquals("", extractYear(""))
    }

    @Test
    fun playbackYearUsesMovieYearDirectly() {
        val movie = Title("m1", Kind.MOVIE, "Inception", year = "2010")
        assertEquals("2010", playbackYear(PlayRequest(movie, null, source, 0L)))
    }

    @Test
    fun playbackYearUsesSeasonYearInsteadOfSeriesRange() {
        val s1e1 = Episode("s1e1", "Ep 1", season = 1, number = 1, year = "2010")
        val s2e1 = Episode("s2e1", "Ep 1", season = 2, number = 1, year = "2012")
        val s2e2 = Episode("s2e2", "Ep 2", season = 2, number = 2, year = "2012")
        val show = Title(
            id = "tt1",
            kind = Kind.SERIES,
            name = "Series",
            year = "2010-2012",
            episodes = listOf(s1e1, s2e1, s2e2)
        )

        assertEquals("2010", playbackYear(PlayRequest(show, s1e1, source, 0L)))
        assertEquals("2012", playbackYear(PlayRequest(show, s2e2, source, 0L)))
        // Even if the resumed episode object predates episode.year, resolve from the season's episodes.
        assertEquals("2012", playbackYear(PlayRequest(show, s2e2.copy(year = ""), source, 0L)))
    }

    @Test
    fun playbackYearOmitsSeriesRangeWhenSeasonYearIsUnknown() {
        val ep = Episode("s1e1", "Ep 1", season = 1, number = 1)
        val rangeShow = Title("tt1", Kind.SERIES, "Series", year = "2010-2012", episodes = listOf(ep))
        val singleYearShow = Title("tt2", Kind.SERIES, "Miniseries", year = "2010", episodes = listOf(ep))

        assertNull(playbackYear(PlayRequest(rangeShow, ep, source, 0L)))
        assertEquals("2010", playbackYear(PlayRequest(singleYearShow, ep, source, 0L)))
    }
}
