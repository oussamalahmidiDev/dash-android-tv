package tv.afterglow

import org.junit.Assert.assertFalse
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
}
