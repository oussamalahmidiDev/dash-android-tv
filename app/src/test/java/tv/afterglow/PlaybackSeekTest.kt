package tv.afterglow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSeekTest {
    @Test
    fun liveRewindClampsToStartOfWindow() {
        assertEquals(0L, liveRewindTarget(10_000L, 30_000L))
        assertEquals(0L, liveRewindTarget(0L, 30_000L))
        assertEquals(0L, liveRewindTarget(30_000L, 30_000L))
    }

    @Test
    fun liveRewindJumpsBackUpTo30Seconds() {
        assertEquals(15_000L, liveRewindTarget(45_000L, 30_000L))
        assertEquals(70_000L, liveRewindTarget(100_000L, 30_000L))
    }

    @Test
    fun liveAdvanceClampsToLivePoint() {
        assertEquals(100_000L, liveAdvanceTarget(95_000L, 100_000L, 10_000L))
        assertEquals(100_000L, liveAdvanceTarget(100_000L, 100_000L, 10_000L))
    }

    @Test
    fun liveAdvanceAdvancesTowardsLivePoint() {
        assertEquals(80_000L, liveAdvanceTarget(70_000L, 100_000L, 10_000L))
    }

    @Test
    fun pendingSeekHoldsPositionUntilPlayerCatchesUp() {
        assertTrue(shouldKeepPendingSeek(pendingTargetMs = 60_000L, playerPositionMs = 50_000L, elapsedSinceSeekMs = 200L, isReady = false))
        assertFalse(shouldKeepPendingSeek(pendingTargetMs = 60_000L, playerPositionMs = 59_100L, elapsedSinceSeekMs = 200L, isReady = false))
        assertFalse(shouldKeepPendingSeek(pendingTargetMs = 60_000L, playerPositionMs = 55_000L, elapsedSinceSeekMs = 500L, isReady = true))
        assertFalse(shouldKeepPendingSeek(pendingTargetMs = 60_000L, playerPositionMs = 50_000L, elapsedSinceSeekMs = 3_000L, isReady = false))
    }

    @Test
    fun formatsSeekDeltasForScrubPill() {
        assertEquals("+10s", formatSeekDelta(10_000L))
        assertEquals("-30s", formatSeekDelta(-30_000L))
        assertEquals("+1m", formatSeekDelta(60_000L))
        assertEquals("+1m 30s", formatSeekDelta(90_000L))
        assertEquals("-2m 10s", formatSeekDelta(-130_000L))
    }

    @Test
    fun findsMatchingDefaultAudioTrack() {
        val options = listOf(
            TrackOption("English · 5.1 E-AC3", selected = true, language = "English"),
            TrackOption("Français · Stereo AAC", selected = false, language = "Français")
        )
        assertEquals(null, findMatchingAudioTrack(options, "Auto"))
        assertEquals("Français · Stereo AAC", findMatchingAudioTrack(options, "French")?.label)
        assertEquals("English · 5.1 E-AC3", findMatchingAudioTrack(options, "English")?.label)
        assertEquals(null, findMatchingAudioTrack(options, "Japanese"))
    }
}
