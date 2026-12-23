package tv.afterglow

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioTest {
    @Test
    fun prefersPcmWhenDecoderAndPcmOutputAreAvailable() {
        assertFalse(
            shouldAllowAudioPassthrough(
                isRawOrUnknown = false,
                delegateSupportsCompressed = true,
                delegateSupportsPcm = true,
                hasMediaCodecDecoder = true
            )
        )
    }

    @Test
    fun fallsBackToPassthroughWhenNoDecoderExists() {
        assertTrue(
            shouldAllowAudioPassthrough(
                isRawOrUnknown = false,
                delegateSupportsCompressed = true,
                delegateSupportsPcm = true,
                hasMediaCodecDecoder = false
            )
        )
    }

    @Test
    fun preservesRawPcmAndRejectsUnsupportedCompressedFormats() {
        assertTrue(
            shouldAllowAudioPassthrough(
                isRawOrUnknown = true,
                delegateSupportsCompressed = true,
                delegateSupportsPcm = true,
                hasMediaCodecDecoder = true
            )
        )
        assertFalse(
            shouldAllowAudioPassthrough(
                isRawOrUnknown = false,
                delegateSupportsCompressed = false,
                delegateSupportsPcm = true,
                hasMediaCodecDecoder = false
            )
        )
    }

    @Test
    fun classifiesRecoverableLiveErrors() {
        assertTrue(isRecoverableLiveError(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
        assertTrue(isRecoverableLiveError(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
        assertTrue(isRecoverableLiveError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404))
        assertTrue(isRecoverableLiveError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503))
        assertFalse(isRecoverableLiveError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401))
        assertFalse(isRecoverableLiveError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertFalse(isRecoverableLiveError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
    }

    @Test
    fun liveRecoveryBudgetEnforcesWindowAndResets() {
        val budget = LiveRecoveryBudget(maxAttemptsInWindow = 3, windowMs = 10_000L)
        assertEquals(250L, budget.nextDelayMs(1_000L))
        assertEquals(750L, budget.nextDelayMs(2_000L))
        assertEquals(1_500L, budget.nextDelayMs(3_000L))
        assertNull(budget.nextDelayMs(4_000L))
        assertEquals(1_500L, budget.nextDelayMs(12_000L))
        budget.reset()
        assertEquals(250L, budget.nextDelayMs(12_500L))
    }
}
