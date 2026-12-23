package tv.afterglow

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsAndOfflineTest {
    @Test
    fun offlineStateRequiresBothInternetAndValidation() {
        assertFalse(evaluateOfflineState(hasInternetCapability = true, isValidated = true))
        assertTrue(evaluateOfflineState(hasInternetCapability = true, isValidated = false))
        assertTrue(evaluateOfflineState(hasInternetCapability = false, isValidated = true))
        assertTrue(evaluateOfflineState(hasInternetCapability = false, isValidated = false))
    }

    @Test
    fun formatsDownloadBytesAndSpeed() {
        assertEquals("512 B", formatDownloadBytes(512))
        assertEquals("256 KB", formatDownloadBytes(256 * 1024L))
        assertEquals("450 MB", formatDownloadBytes(450L * 1024 * 1024))
        assertEquals("1.50 GB", formatDownloadBytes((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("800 B/s", formatDownloadSpeed(800))
        assertEquals("512 KB/s", formatDownloadSpeed(512 * 1024L))
        assertEquals("4.5 MB/s", formatDownloadSpeed((4.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatsActiveDownloadStatusText() {
        val title = Title(id = "tt1234", kind = Kind.MOVIE, name = "Sample")
        val preparing = ActiveDownloadState(
            key = playbackKey(title, null),
            title = title,
            sourceId = "s1",
            phase = DownloadPhase.Preparing,
            peers = 4,
            seeds = 12
        )
        assertEquals("Preparing · 12 seeds · 4 peers", preparing.statusText)

        val downloading = preparing.copy(
            phase = DownloadPhase.Downloading(0.42f),
            bytesDone = 420L * 1024 * 1024,
            totalBytes = 1000L * 1024 * 1024,
            speedBytesPerSec = 5L * 1024 * 1024,
            peers = 6
        )
        assertTrue(downloading.statusText.contains("Downloading 42%"))
        assertTrue(downloading.statusText.contains("5.0 MB/s"))
        assertTrue(downloading.statusText.contains("6 peers"))

        val completed = preparing.copy(
            phase = DownloadPhase.Completed,
            totalBytes = 2L * 1024 * 1024 * 1024
        )
        assertEquals("Downloaded (2.00 GB)", completed.statusText)
    }

    @Test
    fun roundTripsDownloadRecordsJson() {
        val title = Title(id = "tt9999", kind = Kind.SERIES, name = "Test Show")
        val ep = Episode(id = "tt9999:1:2", name = "Episode Two", season = 1, number = 2)
        val src = Source(provider = "Torrentio", label = "1080p", magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567")
        val rec = DownloadRecord(
            key = playbackKey(title, ep),
            title = title,
            episode = ep,
            sourceId = src.sourceId,
            sourceLabel = src.label,
            localPath = "/data/user/0/tv.afterglow.phone/files/dash-downloads/files/abc/video.mkv",
            fileSize = 1_234_567_890L,
            completedAt = 1700000000000L
        )
        val encoded = json.encodeToString(rec)
        val decoded = json.decodeFromString<DownloadRecord>(encoded)
        assertEquals(rec, decoded)
    }

    @Test
    fun cleansReleaseTitleAndExtraTags() {
        val src = Source(
            provider = "Torrentio",
            label = "Torrentio · 4K · HDR10+",
            description = "Dune.Part.Two.2024.2160p.WEB-DL.HDR10+\n👤 140 💾 18.4 GB ⚙️ 1337x",
            magnet = "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01"
        )
        assertEquals("Dune.Part.Two.2024.2160p.WEB-DL.HDR10+", src.cleanedReleaseTitle())
        assertEquals("HDR10+", src.extraLabelTags())
        assertNotEquals(src.sourceId, src.copy(fileIndex = 2).sourceId)
    }
}
