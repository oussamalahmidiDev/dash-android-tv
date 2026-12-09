package tv.afterglow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingTest {
    private val show = Title("show", Kind.SERIES, "Show")
    private val episodeOne = Episode("one", "Episode one", season = 1, number = 1)
    private val episodeTwo = Episode("two", "Episode two", season = 1, number = 2)
    private val episodeThree = Episode("three", "Episode three", season = 2, number = 1)

    @Test
    fun showsOnlyTheMostRecentlyWatchedEpisode() {
        val old = Resume(show, episodeOne, 120_000, 1, 300_000)
        val recent = Resume(show, episodeTwo, 180_000, 2, 300_000)
        val sourceSelection = Resume(show, episodeThree, 0, 3)

        assertEquals(listOf(recent), latestResumes(listOf(old, sourceSelection, recent)))
    }

    @Test
    fun completionDoesNotBringBackAnOlderEpisode() {
        val old = Resume(show, episodeOne, 120_000, 1, 300_000)
        val recent = Resume(show, episodeTwo, 240_000, 2, 300_000)

        assertEquals(listOf(recent), latestResumes(listOf(old, recent)))
        assertEquals(emptyList<Resume>(), latestResumes(listOf(old, recent.copy(position = 240_001))))
        assertEquals(emptyList<Resume>(), latestResumes(listOf(old, recent.copy(ended = true))))
    }

    @Test
    fun marksNearEndEpisodesAsWatchedEvenIfEndedFlagNotSet() {
        val creditsStopped = Resume(show, episodeOne, position = 2_650_000, updated = 1, duration = 2_700_000, ended = false)
        assertTrue(creditsStopped.isWatched)
        assertFalse(creditsStopped.canResume)

        val ninetySixPercent = Resume(show, episodeTwo, position = 2_880_000, updated = 2, duration = 3_000_000, ended = false)
        assertTrue(ninetySixPercent.isWatched)
        assertFalse(ninetySixPercent.canResume)

        val midEpisode = Resume(show, episodeThree, position = 1_200_000, updated = 3, duration = 2_700_000, ended = false)
        assertFalse(midEpisode.isWatched)
        assertTrue(midEpisode.canResume)
    }

    @Test
    fun remembersLatestPlayedEpisodeAndAdvancesToNextEpisode() {
        val ep1Watched = Resume(show, episodeOne, 0, updated = 10, duration = 2_700_000, ended = true)
        val ep2Watched = Resume(show, episodeTwo, 2_660_000, updated = 20, duration = 2_700_000, ended = false)
        val ep3SourceOnly = Resume(show, episodeThree, 0, updated = 30, duration = null, ended = false)

        val latest = latestTitleActivity(listOf(ep1Watched, ep2Watched, ep3SourceOnly), show.key)
        assertEquals(ep2Watched, latest)

        val episodes = listOf(episodeOne, episodeTwo, episodeThree)
        assertEquals(episodeThree, nextEpisodeAfter(episodes, latest?.episode))
        assertNull(nextEpisodeAfter(episodes, episodeThree))
    }
}
