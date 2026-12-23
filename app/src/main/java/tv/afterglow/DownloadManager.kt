package tv.afterglow

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.FileStorage
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.swig.settings_pack.bool_types
import com.frostwire.jlibtorrent.swig.settings_pack.int_types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal sealed class DownloadPhase {
    data object Idle : DownloadPhase()
    data object Preparing : DownloadPhase()
    data class Downloading(val progress: Float) : DownloadPhase()
    data object Completed : DownloadPhase()
    data class Failed(val message: String) : DownloadPhase()
}

@Serializable
internal data class DownloadRecord(
    val key: String,
    val title: Title,
    val episode: Episode? = null,
    val sourceId: String,
    val sourceLabel: String,
    val localPath: String,
    val fileSize: Long,
    val completedAt: Long
)

@Serializable
internal data class PendingDownloadRecord(
    val key: String,
    val title: Title,
    val episode: Episode? = null,
    val source: Source
)

internal data class ActiveDownloadState(
    val key: String,
    val title: Title,
    val episode: Episode? = null,
    val sourceId: String,
    val phase: DownloadPhase,
    val bytesDone: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val peers: Int = 0,
    val seeds: Int = 0,
    val localPath: String? = null
) {
    val statusText: String
        get() = when (phase) {
            is DownloadPhase.Idle -> "Download for offline playback"
            is DownloadPhase.Preparing -> {
                if (peers > 0 || seeds > 0) "Preparing · $seeds seeds · $peers peers"
                else "Preparing download…"
            }
            is DownloadPhase.Downloading -> {
                val pct = (phase.progress * 100f).toInt().coerceIn(0, 100)
                buildList {
                    add("Downloading $pct%")
                    if (speedBytesPerSec > 0L) add(formatDownloadSpeed(speedBytesPerSec))
                    if (totalBytes > 0L) add("${formatDownloadBytes(bytesDone)} / ${formatDownloadBytes(totalBytes)}")
                    else if (bytesDone > 0L) add(formatDownloadBytes(bytesDone))
                    if (peers > 0) add("$peers peers")
                }.joinToString(" · ")
            }
            is DownloadPhase.Completed -> {
                if (totalBytes > 0L) "Downloaded (${formatDownloadBytes(totalBytes)})"
                else "Downloaded"
            }
            is DownloadPhase.Failed -> "Failed: ${phase.message}"
        }
}

internal fun formatDownloadBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", safe / 1_073_741_824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.0f MB", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.0f KB", safe / 1_024.0)
        else -> "$safe B"
    }
}

internal fun formatDownloadSpeed(bytesPerSec: Long): String {
    val safe = bytesPerSec.coerceAtLeast(0L)
    return when {
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", safe / 1_048_576.0)
        safe >= 1_024L -> String.format(Locale.US, "%.0f KB/s", safe / 1_024.0)
        else -> "$safe B/s"
    }
}

internal class DownloadManager(
    context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "AfterglowDownloads"
        private const val SEGMENT_COUNT = 6
        private const val MIN_SEGMENTED_BYTES = 4L * 1024L * 1024L
        private val SUPPORTED_VIDEO_EXTS = setOf("mp4", "m4v", "mkv", "webm", "ts", "m2ts", "mov", "avi")
        private val ADAPTIVE_EXTS = setOf("m3u8", "mpd", "ism", "isml")
    }

    private val appContext = context.applicationContext
    private val baseDir = File(appContext.filesDir, "dash-downloads")
    private val downloadsDir = File(baseDir, "files")
    private val indexFile = File(baseDir, "downloads-index.json")
    private val pendingFile = File(baseDir, "downloads-pending.json")
    private val metaCache = TorrentCache(File(appContext.cacheDir, "torrent-media"))

    var active by mutableStateOf<Map<String, ActiveDownloadState>>(emptyMap()); private set
    var completed by mutableStateOf<Map<String, DownloadRecord>>(emptyMap()); private set

    private val pendingRecords = ConcurrentHashMap<String, PendingDownloadRecord>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val torrentSessions = ConcurrentHashMap<String, SessionManager>()

    init {
        scope.launch {
            val loadedCompleted = withContext(Dispatchers.IO) { readCompletedIndex() }
            completed = loadedCompleted
            val savedPending = withContext(Dispatchers.IO) { readPendingIndex() }
            for (rec in savedPending) {
                if (completed[rec.key] == null) {
                    startDownload(rec.title, rec.episode, rec.source)
                }
            }
        }
    }

    val completedList: List<DownloadRecord>
        get() = completed.values.sortedByDescending(DownloadRecord::completedAt)

    val activeList: List<ActiveDownloadState>
        get() = active.values.sortedBy { it.title.name.lowercase(Locale.ROOT) }

    val activeCount: Int
        get() = active.values.count {
            it.phase is DownloadPhase.Preparing || it.phase is DownloadPhase.Downloading
        }

    fun state(title: Title, episode: Episode?): ActiveDownloadState {
        val key = playbackKey(title, episode)
        active[key]?.let { return it }
        completed[key]?.let { done ->
            if (File(done.localPath).isFile) {
                return ActiveDownloadState(
                    key = key,
                    title = done.title,
                    episode = done.episode,
                    sourceId = done.sourceId,
                    phase = DownloadPhase.Completed,
                    bytesDone = done.fileSize,
                    totalBytes = done.fileSize,
                    localPath = done.localPath
                )
            } else {
                completed = completed - key
                persistCompletedAsync()
            }
        }
        return ActiveDownloadState(key = key, title = title, episode = episode, sourceId = "", phase = DownloadPhase.Idle)
    }

    fun state(title: Title, episode: Episode?, source: Source): ActiveDownloadState {
        val base = state(title, episode)
        if (base.sourceId == source.sourceId) return base
        if (base.phase is DownloadPhase.Completed) return base
        return ActiveDownloadState(key = base.key, title = title, episode = episode, sourceId = source.sourceId, phase = DownloadPhase.Idle)
    }

    fun completedFile(title: Title, episode: Episode?): File? {
        val key = playbackKey(title, episode)
        val rec = completed[key] ?: return null
        val file = File(rec.localPath)
        return file.takeIf(File::isFile)
    }

    fun startDownload(title: Title, episode: Episode?, source: Source) {
        val key = playbackKey(title, episode)
        cancelDownload(key, removeFiles = false)

        pendingRecords[key] = PendingDownloadRecord(key, title, episode, source)
        persistPendingAsync()

        active = active + (key to ActiveDownloadState(
            key = key,
            title = title,
            episode = episode,
            sourceId = source.sourceId,
            phase = DownloadPhase.Preparing
        ))

        when {
            source.isTorrent && !source.magnet.isNullOrBlank() ->
                startTorrentDownload(key, title, episode, source, source.magnet)
            !source.url.isNullOrBlank() ->
                startDirectDownload(key, title, episode, source, source.url)
            else -> updateActive(key) { it.copy(phase = DownloadPhase.Failed("No playable address")) }
        }
    }

    fun cancelDownload(title: Title, episode: Episode?) {
        cancelDownload(playbackKey(title, episode), removeFiles = true)
    }

    fun cancelDownload(key: String, removeFiles: Boolean) {
        if (removeFiles) {
            pendingRecords.remove(key)
            persistPendingAsync()
        }
        jobs.remove(key)?.cancel()
        val session = torrentSessions.remove(key)
        if (session != null || removeFiles) {
            scope.launch(Dispatchers.IO) {
                try {
                    if (session != null && session.isRunning) session.stop()
                } catch (_: Exception) {
                }
                if (removeFiles) {
                    val itemDir = File(downloadsDir, digest(key))
                    if (itemDir.exists()) itemDir.deleteRecursively()
                }
            }
        }
        active = active - key
    }

    fun deleteCompleted(title: Title, episode: Episode?) {
        deleteCompleted(playbackKey(title, episode))
    }

    fun deleteCompleted(key: String) {
        cancelDownload(key, removeFiles = true)
        val record = completed[key]
        if (record != null) {
            completed = completed - key
            persistCompletedAsync()
            scope.launch(Dispatchers.IO) {
                attempt { File(record.localPath).delete() }
                val itemDir = File(downloadsDir, digest(key))
                if (itemDir.exists()) attempt { itemDir.deleteRecursively() }
            }
        }
    }

    fun close() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        val sessions = torrentSessions.values.toList()
        torrentSessions.clear()
        sessions.forEach { s ->
            try {
                if (s.isRunning) s.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun updateActive(key: String, transform: (ActiveDownloadState) -> ActiveDownloadState) {
        val current = active[key] ?: return
        active = active + (key to transform(current))
    }

    private fun markCompleted(
        key: String,
        title: Title,
        episode: Episode?,
        source: Source,
        localPath: String,
        fileSize: Long
    ) {
        val record = DownloadRecord(
            key = key,
            title = title,
            episode = episode,
            sourceId = source.sourceId,
            sourceLabel = source.label,
            localPath = localPath,
            fileSize = fileSize,
            completedAt = System.currentTimeMillis()
        )
        completed = completed + (key to record)
        active = active - key
        pendingRecords.remove(key)
        jobs.remove(key)
        persistCompletedAsync()
        persistPendingAsync()
    }

    // MARK: - Direct HTTP Download (6 Parallel Range Segments + Single-Stream Fallback)

    private fun startDirectDownload(
        key: String,
        title: Title,
        episode: Episode?,
        source: Source,
        rawUrl: String
    ) {
        val parsed = try {
            Network.checked(rawUrl, source.allowHttp)
        } catch (e: Exception) {
            updateActive(key) { it.copy(phase = DownloadPhase.Failed(e.message ?: "Invalid stream URL")) }
            return
        }

        val itemDir = File(downloadsDir, digest(key))
        val pathExt = parsed.encodedPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in ADAPTIVE_EXTS || rawUrl.lowercase(Locale.ROOT).contains(".m3u8")) {
            updateActive(key) {
                it.copy(phase = DownloadPhase.Failed("Adaptive HLS/DASH streams can’t be downloaded directly."))
            }
            return
        }
        val ext = if (pathExt in SUPPORTED_VIDEO_EXTS) pathExt else "mp4"
        val destFile = File(itemDir, "video.$ext")

        val client = Network.client(source.allowHttp).newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val job = scope.launch {
            try {
                var totalLength = -1L
                var supportsRanges = false
                var effectiveUrl = parsed.toString()
                var isAdaptive = false

                withContext(Dispatchers.IO) {
                    val headReq = Request.Builder()
                        .head()
                        .url(parsed)
                        .header("User-Agent", effectiveStreamUserAgent(source.headers))
                        .apply { source.headers.forEach { (k, v) -> header(k, v) } }
                        .build()
                    attempt {
                        client.newCall(headReq).execute().use { resp ->
                            if (resp.isSuccessful) {
                                effectiveUrl = resp.request.url.toString()
                                totalLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                                val acceptRanges = resp.header("Accept-Ranges")?.lowercase(Locale.ROOT).orEmpty()
                                supportsRanges = acceptRanges.contains("bytes")
                                val contentType = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                                if (contentType.contains("mpegurl") || contentType.contains("dash+xml")) {
                                    isAdaptive = true
                                }
                            }
                        }
                    }
                }

                if (!isActive) return@launch
                if (isAdaptive) {
                    updateActive(key) {
                        it.copy(phase = DownloadPhase.Failed("Adaptive HLS/DASH streams can’t be downloaded directly."))
                    }
                    return@launch
                }

                if (supportsRanges && totalLength >= MIN_SEGMENTED_BYTES) {
                    val segmentedOk = runSegmentedHttpDownload(
                        key = key,
                        client = client,
                        url = effectiveUrl,
                        headers = source.headers,
                        itemDir = itemDir,
                        destFile = destFile,
                        totalLength = totalLength
                    )
                    if (segmentedOk) {
                        markCompleted(key, title, episode, source, destFile.absolutePath, destFile.length().takeIf { it > 0L } ?: totalLength)
                        return@launch
                    }
                }

                if (!isActive) return@launch
                val size = runSingleStreamHttpDownload(
                    key = key,
                    client = client,
                    url = effectiveUrl,
                    headers = source.headers,
                    itemDir = itemDir,
                    destFile = destFile
                )
                if (isActive) {
                    markCompleted(key, title, episode, source, destFile.absolutePath, size)
                }
            } catch (cancelled: CancellationException) {
                withContext(Dispatchers.IO) { attempt { File(itemDir, "video.part").delete() } }
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Direct download failed for $key", e)
                withContext(Dispatchers.IO) { attempt { File(itemDir, "video.part").delete() } }
                updateActive(key) { it.copy(phase = DownloadPhase.Failed(e.message ?: "Download failed")) }
            }
        }
        jobs[key] = job
    }

    private suspend fun runSegmentedHttpDownload(
        key: String,
        client: okhttp3.OkHttpClient,
        url: String,
        headers: Map<String, String>,
        itemDir: File,
        destFile: File,
        totalLength: Long
    ): Boolean {
        val tmpFile = File(itemDir, "video.part")
        return try {
            withContext(Dispatchers.IO) {
                if (!itemDir.exists()) itemDir.mkdirs()
                if (tmpFile.exists()) tmpFile.delete()
                RandomAccessFile(tmpFile, "rw").use { raf ->
                    raf.setLength(totalLength)
                    val channel = raf.channel
                    val totalDownloaded = AtomicLong(0L)
                    val userAgent = effectiveStreamUserAgent(headers)

                    coroutineScope {
                        val reporter = launch {
                            var lastBytes = 0L
                            var lastTime = SystemClock.elapsedRealtime()
                            while (isActive) {
                                delay(500L)
                                val now = SystemClock.elapsedRealtime()
                                val done = totalDownloaded.get()
                                val dtSec = ((now - lastTime).coerceAtLeast(100L)) / 1000.0
                                val speed = ((done - lastBytes) / dtSec).toLong().coerceAtLeast(0L)
                                lastBytes = done
                                lastTime = now
                                val frac = (done.toDouble() / totalLength.coerceAtLeast(1L)).toFloat().coerceIn(0f, 1f)
                                withContext(Dispatchers.Main) {
                                    updateActive(key) {
                                        it.copy(
                                            phase = DownloadPhase.Downloading(frac),
                                            bytesDone = done,
                                            totalBytes = totalLength,
                                            speedBytesPerSec = speed
                                        )
                                    }
                                }
                            }
                        }

                        try {
                            val segSize = totalLength / SEGMENT_COUNT
                            (0 until SEGMENT_COUNT).map { seg ->
                                val start = seg * segSize
                                val end = if (seg == SEGMENT_COUNT - 1) totalLength - 1 else start + segSize - 1
                                async(Dispatchers.IO) {
                                    val req = Request.Builder()
                                        .url(url)
                                        .header("User-Agent", userAgent)
                                        .header("Range", "bytes=$start-$end")
                                        .apply { headers.forEach { (k, v) -> header(k, v) } }
                                        .build()
                                    val call = client.newCall(req)
                                    try {
                                        call.execute().use { resp ->
                                            if (resp.code != 206 && resp.code != 200) {
                                                throw FeedError("Server refused range segment (HTTP ${resp.code})")
                                            }
                                            val stream = resp.body?.byteStream() ?: throw FeedError("Empty segment response")
                                            val buf = ByteArray(65_536)
                                            var writeOffset = start
                                            var remaining = end - start + 1
                                            while (remaining > 0L) {
                                                if (!isActive) throw CancellationException()
                                                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                                                val read = stream.read(buf, 0, toRead)
                                                if (read < 0) break
                                                val bb = ByteBuffer.wrap(buf, 0, read)
                                                while (bb.hasRemaining()) {
                                                    val written = channel.write(bb, writeOffset)
                                                    writeOffset += written
                                                }
                                                remaining -= read
                                                totalDownloaded.addAndGet(read.toLong())
                                            }
                                            if (remaining > 0L) throw FeedError("Incomplete range segment")
                                        }
                                    } catch (e: CancellationException) {
                                        call.cancel()
                                        throw e
                                    }
                                }
                            }.awaitAll()
                        } finally {
                            reporter.cancel()
                        }
                    }
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
            }
            true
        } catch (cancelled: CancellationException) {
            attempt { tmpFile.delete() }
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "Segmented download failed for $key, falling back to single stream: ${e.message}")
            attempt { tmpFile.delete() }
            false
        }
    }

    private suspend fun runSingleStreamHttpDownload(
        key: String,
        client: okhttp3.OkHttpClient,
        url: String,
        headers: Map<String, String>,
        itemDir: File,
        destFile: File
    ): Long = withContext(Dispatchers.IO) {
        if (!itemDir.exists()) itemDir.mkdirs()
        val tmpFile = File(itemDir, "video.part")
        if (tmpFile.exists()) tmpFile.delete()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", effectiveStreamUserAgent(headers))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        val call = client.newCall(req)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw FeedError("Server returned HTTP ${resp.code}")
                val body = resp.body ?: throw FeedError("Empty response")
                val totalBytes = body.contentLength()
                var done = 0L
                var lastBytes = 0L
                var lastReport = SystemClock.elapsedRealtime()

                tmpFile.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            if (!isActive) throw CancellationException()
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            done += read
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastReport >= 500L) {
                                val dtSec = ((now - lastReport).coerceAtLeast(100L)) / 1000.0
                                val speed = ((done - lastBytes) / dtSec).toLong().coerceAtLeast(0L)
                                lastBytes = done
                                lastReport = now
                                val frac = if (totalBytes > 0L) (done.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f) else 0f
                                withContext(Dispatchers.Main) {
                                    updateActive(key) {
                                        it.copy(
                                            phase = DownloadPhase.Downloading(frac),
                                            bytesDone = done,
                                            totalBytes = totalBytes.coerceAtLeast(0L),
                                            speedBytesPerSec = speed
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                destFile.length().takeIf { it > 0L } ?: done
            }
        } catch (cancelled: CancellationException) {
            call.cancel()
            attempt { tmpFile.delete() }
            throw cancelled
        }
    }

    // MARK: - Torrent Download (jlibtorrent)

    private fun startTorrentDownload(
        key: String,
        title: Title,
        episode: Episode?,
        source: Source,
        magnet: String
    ) {
        val itemDir = File(downloadsDir, digest(key))
        val job = scope.launch {
            var session: SessionManager? = null
            var finishedCleanly = false
            try {
                val preparedMagnet = if (!magnet.contains("&tr=")) {
                    buildString {
                        append(magnet)
                        DEFAULT_TRACKERS.forEach { append("&tr=").append(Uri.encode(it)) }
                    }
                } else magnet

                val params = AddTorrentParams.parseMagnetUri(preparedMagnet)
                val hash = params.getInfoHashes()
                val torrentKey = if (hash.hasV1()) hash.v1.toHex() else hash.v2.toHex()
                val metadataKey = "$torrentKey.metadata"

                withContext(Dispatchers.IO) {
                    if (!itemDir.exists() && !itemDir.mkdirs()) {
                        throw FeedError("There’s no space to prepare torrent download.")
                    }
                    val settings = SettingsPack().apply {
                        setEnableDht(true)
                        setEnableLsd(true)
                        setBoolean(bool_types.enable_upnp.swigValue(), true)
                        setBoolean(bool_types.enable_natpmp.swigValue(), true)
                        setMaxMetadataSize(4 * 1024 * 1024)
                        uploadRateLimit(128 * 1024)
                        listenInterfaces("0.0.0.0:0,[::]:0")
                        connectionsLimit(200)
                        setInteger(int_types.connection_speed.swigValue(), 50)
                        setInteger(int_types.max_out_request_queue.swigValue(), 1500)
                    }
                    val mgr = SessionManager(true)
                    mgr.start(SessionParams(settings).apply { setPosixDiskIO() })
                    session = mgr
                    torrentSessions[key] = mgr

                    val native = params.swig()
                    val savedInfo = metaCache.entry(metadataKey)?.let { saved ->
                        attempt { TorrentInfo(saved) }?.takeIf {
                            if (hash.hasV1()) it.infoHashV1() == hash.v1 else it.infoHashV2() == hash.v2
                        }
                    }
                    if (savedInfo != null) {
                        native.set_ti(savedInfo.swig())
                    }
                    native.setSave_path(itemDir.absolutePath)
                    native.setFlags(
                        native.getFlags()
                            .and_(TorrentFlags.AUTO_MANAGED.inv())
                            .and_(TorrentFlags.PAUSED.inv())
                            .or_(TorrentFlags.UPLOAD_MODE)
                    )
                    mgr.swig().async_add_torrent(native)
                }

                val mgr = checkNotNull(session)
                var targetFileIndex = -1
                var targetFile: File? = null
                var targetFileSize = 0L
                val started = SystemClock.elapsedRealtime()
                var foundPeer = false

                while (isActive) {
                    val poll = withContext(Dispatchers.IO) {
                        val handle = if (hash.hasV1()) mgr.find(hash.v1) else mgr.find(hash.v2)
                        val validHandle = handle?.takeIf { it.isValid } ?: return@withContext null
                        val st = validHandle.status()
                        val errCode = st.errorCode().value()
                        if (errCode != 0) throw FeedError("Torrent storage error ($errCode)")

                        val peers = st.numPeers()
                        val seeds = st.numSeeds()
                        val rate = st.downloadRate().toLong()

                        if (peers > 0) foundPeer = true

                        if (!st.hasMetadata()) {
                            val timeoutMs = if (foundPeer) 90_000L else 60_000L
                            if (SystemClock.elapsedRealtime() - started > timeoutMs) {
                                throw FeedError(
                                    if (foundPeer) "Timed out retrieving torrent metadata."
                                    else "No peers found for this torrent."
                                )
                            }
                            return@withContext TorrentPollResult(0, 0f, 0L, 0L, rate, peers, seeds, null)
                        }

                        if (targetFileIndex < 0) {
                            val info = validHandle.torrentFile()
                            if (metaCache.entry(metadataKey) == null) {
                                attempt {
                                    val bytes = info.bencode()
                                    metaCache.put(metadataKey, bytes.size.toLong()) { it.write(bytes) }
                                }
                            }
                            val files = info.files()
                            val videos = (0 until files.numFiles()).mapNotNull { idx ->
                                if (files.fileFlags(idx).and_(FileStorage.FLAG_SYMLINK).nonZero()) return@mapNotNull null
                                if (files.padFileAt(idx)) return@mapNotNull null
                                val relPath = files.filePath(idx)
                                val size = files.fileSize(idx)
                                val candidate = File(itemDir, relPath).canonicalFile
                                if (File(relPath).isAbsolute || !candidate.path.startsWith(itemDir.canonicalPath + File.separator)) {
                                    return@mapNotNull null
                                }
                                if (size <= 0L || candidate.name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in SUPPORTED_VIDEO_EXTS) {
                                    null
                                } else {
                                    Triple(idx, candidate, size)
                                }
                            }
                            if (videos.isEmpty()) throw FeedError("This torrent contains no supported video files.")
                            val chosen = videos.firstOrNull { it.first == source.fileIndex }
                                ?: videos.maxByOrNull { it.third }!!
                            targetFileIndex = chosen.first
                            targetFile = chosen.second
                            targetFileSize = chosen.third

                            if (itemDir.usableSpace < targetFileSize + 32L * 1024L * 1024L) {
                                throw FeedError("Not enough free storage space for this download.")
                            }

                            val priorities = Array(files.numFiles()) { idx ->
                                if (idx == targetFileIndex) Priority.SEVEN else Priority.IGNORE
                            }
                            validHandle.prioritizeFiles(priorities)
                            validHandle.unsetFlags(TorrentFlags.UPLOAD_MODE)
                            return@withContext TorrentPollResult(1, 0f, 0L, targetFileSize, rate, peers, seeds, null)
                        }

                        val fileProg = validHandle.fileProgress()
                        val done = fileProg.getOrNull(targetFileIndex) ?: st.totalWantedDone()
                        val total = targetFileSize.takeIf { it > 0L } ?: st.totalWanted().coerceAtLeast(1L)
                        val progress = (done.toDouble() / total.coerceAtLeast(1L)).toFloat().coerceIn(0f, 1f)
                        val resolvedTarget = targetFile
                        val isDone = (done >= total && resolvedTarget?.isFile == true) ||
                            ((st.isFinished() || st.isSeeding()) && resolvedTarget?.isFile == true)

                        if (isDone) {
                            TorrentPollResult(2, 1f, total, total, 0L, peers, seeds, checkNotNull(resolvedTarget).absolutePath)
                        } else {
                            TorrentPollResult(1, progress, done, total, rate, peers, seeds, null)
                        }
                    }

                    if (poll != null) {
                        when (poll.state) {
                            0 -> updateActive(key) {
                                it.copy(phase = DownloadPhase.Preparing, peers = poll.peers, seeds = poll.seeds)
                            }
                            1 -> updateActive(key) {
                                it.copy(
                                    phase = DownloadPhase.Downloading(poll.progress),
                                    bytesDone = poll.bytesDone,
                                    totalBytes = poll.totalBytes,
                                    speedBytesPerSec = poll.rate,
                                    peers = poll.peers,
                                    seeds = poll.seeds
                                )
                            }
                            2 -> {
                                finishedCleanly = true
                                val finalPath = checkNotNull(poll.path)
                                torrentSessions.remove(key)
                                withContext(Dispatchers.IO) {
                                    try { if (mgr.isRunning) mgr.stop() } catch (_: Exception) {}
                                }
                                markCompleted(key, title, episode, source, finalPath, poll.totalBytes)
                                return@launch
                            }
                        }
                    }

                    delay(700L)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Torrent download failed for $key", e)
                updateActive(key) { it.copy(phase = DownloadPhase.Failed(e.message ?: "Torrent download failed")) }
            } catch (linkage: LinkageError) {
                updateActive(key) { it.copy(phase = DownloadPhase.Failed("Torrent downloads are unavailable on this device.")) }
            } finally {
                if (!finishedCleanly) {
                    val mgr = torrentSessions.remove(key) ?: session
                    if (mgr != null) {
                        withContext(Dispatchers.IO) {
                            try { if (mgr.isRunning) mgr.stop() } catch (_: Exception) {}
                        }
                    }
                }
            }
        }
        jobs[key] = job
    }

    private data class TorrentPollResult(
        val state: Int,
        val progress: Float,
        val bytesDone: Long,
        val totalBytes: Long,
        val rate: Long,
        val peers: Int,
        val seeds: Int,
        val path: String?
    )

    // MARK: - Persistence

    private fun readCompletedIndex(): Map<String, DownloadRecord> {
        if (!indexFile.isFile) return emptyMap()
        val list = attempt { json.decodeFromString<List<DownloadRecord>>(indexFile.readText()) }.orEmpty()
        return list.filter { File(it.localPath).isFile }.associateBy(DownloadRecord::key)
    }

    private fun readPendingIndex(): List<PendingDownloadRecord> {
        if (!pendingFile.isFile) return emptyList()
        return attempt { json.decodeFromString<List<PendingDownloadRecord>>(pendingFile.readText()) }.orEmpty()
    }

    private fun persistCompletedAsync() {
        val snapshot = completed.values.toList()
        scope.launch(Dispatchers.IO) {
            attempt {
                if (!baseDir.exists()) baseDir.mkdirs()
                val tmp = File(baseDir, "downloads-index.json.tmp")
                tmp.writeText(json.encodeToString(snapshot))
                if (!tmp.renameTo(indexFile)) {
                    tmp.copyTo(indexFile, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }

    private fun persistPendingAsync() {
        val snapshot = pendingRecords.values.toList()
        scope.launch(Dispatchers.IO) {
            attempt {
                if (!baseDir.exists()) baseDir.mkdirs()
                val tmp = File(baseDir, "downloads-pending.json.tmp")
                tmp.writeText(json.encodeToString(snapshot))
                if (!tmp.renameTo(pendingFile)) {
                    tmp.copyTo(pendingFile, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }
}
