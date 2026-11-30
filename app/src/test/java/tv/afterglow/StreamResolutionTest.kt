package tv.afterglow

import androidx.media3.common.MimeTypes
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamResolutionTest {
    @Test
    fun inferStreamMimeRecognizesExtensionlessHlsFromPenguDescription() {
        val url = "https://pengu.uk/play/I9d2m3ALrFHQ?psig=123".toHttpUrlOrNull()
        val cinejoy = "📡 Succession S01E01 • S01E01 | 🎞️ 4K • HLS • HEVC • 10-bit • HDR • 23.3 Mbps"
        val vidy = "📡 Succession - S1E1 • S01E01 | 🎞️ HLS | 🛰️ Source: Vidy · Reno"
        assertEquals(MimeTypes.APPLICATION_M3U8, inferStreamMime(url, cinejoy))
        assertEquals(MimeTypes.APPLICATION_M3U8, inferStreamMime(url, vidy))
    }

    @Test
    fun inferStreamMimeLeavesProgressiveExtensionlessStreamsNull() {
        val url = "https://pengu.uk/play/xOTk4vJtb0jZz?psig=123".toHttpUrlOrNull()
        val vidlink = "📡 Succession S01E01 • S01E01 | 🎞️ 1080p • MP4 • ~2.8 Mbps | 🛰️ Source: VidLink"
        val pixeldrain = "📡 Succession (2018) • S01E01 | 🎞️ 1080p • MKV • BluRay • x264 • ~16.8 Mbps"
        assertNull(inferStreamMime(url, vidlink))
        assertNull(inferStreamMime(url, pixeldrain))
    }

    @Test
    fun inferStreamMimeDoesNotMisclassifyFalseSubstrings() {
        val url = "https://pengu.uk/play/abc".toHttpUrlOrNull()
        assertNull(inferStreamMime(url, "Flashlight • 1080p • MP4"))
        assertNull(inferStreamMime(url, "Showdown • HLS • MP4"))
    }

    @Test
    fun effectiveStreamUserAgentAvoidsChromeSpoofUnlessProvided() {
        assertEquals(DefaultPlayerUserAgent, effectiveStreamUserAgent(emptyMap()))
        assertEquals(DefaultPlayerUserAgent, effectiveStreamUserAgent(mapOf("Referer" to "https://cinejoy.pk/", "User-Agent" to "  ")))
        val vidyUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/125.0.0.0 Safari/537.36"
        assertEquals(vidyUa, effectiveStreamUserAgent(mapOf("user-agent" to vidyUa)))
    }

    @Test
    fun sniffStreamMimeTypeDetectsPlaylistAndManifests() {
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            sniffStreamMimeType("/direct/external/abc", "application/vnd.apple.mpegurl; charset=utf-8", null)
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            sniffStreamMimeType("/play/abc", "text/plain", "#EXTM3U\n#EXT-X-VERSION:7")
        )
        assertNull(sniffStreamMimeType("/api/file/xZgEZBn1", "video/x-matroska", "\u001AEß£"))
    }
}
