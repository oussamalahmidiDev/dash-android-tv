package tv.afterglow

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

internal val json = Json { ignoreUnknownKeys = true }

@Serializable
internal enum class Kind(val label: String) {
    LIVE("Live TV"), MOVIE("Movies"), SERIES("Series"), HIDDEN("Hidden")
}

@Serializable
internal data class Playlist(
    val url: String, val guide: String = "", val allowHttp: Boolean = false,
    val groups: Map<String, Kind> = emptyMap(), val enabled: Boolean = true
) {
    val key get() = digest(url)
    val displayName get() = playlistDisplayName(url)
}

@Serializable
internal data class FeedEntry(
    val id: String, val title: String, val url: String, val group: String,
    val channelId: String = "", val image: String = "", val mime: String? = null,
    val headers: Map<String, String> = emptyMap()
)

@Serializable
internal data class ImportedPlaylist(
    val playlist: Playlist,
    val entries: List<FeedEntry> = emptyList(),
    val guide: List<Program> = emptyList()
)

@Serializable
internal data class Program(val channel: String, val start: Long, val end: Long, val title: String)

@Serializable
internal data class Title(
    val id: String, val kind: Kind, val name: String,
    val poster: String = "", val backdrop: String = "", val description: String = "",
    val year: String = "", val provider: String = "", val group: String = "",
    val episodes: List<Episode> = emptyList(), val allowHttp: Boolean = false, val iptv: Boolean = false,
    val genre: String = "", val logo: String = "", val runtime: String = "",
    val cast: List<String> = emptyList(),
    val genres: List<String> = emptyList()
) {
    val key get() = "${if (iptv) "playlist/" else ""}${kind.name}:$id"
    val allGenres get() = genres.ifEmpty { listOfNotNull(genre.takeIf(String::isNotBlank)) }
}

@Serializable
internal data class Episode(
    val id: String, val name: String, val season: Int? = null, val number: Int? = null,
    val thumbnail: String = "", val year: String = ""
)

@Serializable
internal data class Catalog(
    val id: String, val type: String, val name: String, val search: Boolean,
    val skip: Boolean, val required: List<String>
)

@Serializable
internal data class Resource(
    val name: String, val types: List<String> = emptyList(),
    val prefixes: List<String> = emptyList()
)

@Serializable
internal data class Addon(
    val url: String, val name: String, val allowHttp: Boolean,
    val types: List<String>, val prefixes: List<String>,
    val resources: List<Resource>, val catalogs: List<Catalog>,
    val enabled: Boolean = true
) {
    val key get() = digest(url)
    fun supports(resource: String, type: String, id: String): Boolean =
        enabled && resources.any {
            if (it.name != resource) return@any false
            val supportedTypes = it.types.ifEmpty { types }
            val supportedPrefixes = it.prefixes.ifEmpty { prefixes }
            (supportedTypes.isEmpty() || type in supportedTypes) &&
                (supportedPrefixes.isEmpty() || supportedPrefixes.any(id::startsWith))
        }
}

@Serializable
internal data class Subtitle(
    val url: String, val language: String, val label: String = "", val source: String = ""
)

@Serializable
internal data class Source(
    val provider: String, val label: String, val url: String? = null,
    val magnet: String? = null, val fileIndex: Int? = null,
    val mime: String? = null, val subtitles: List<Subtitle> = emptyList(),
    val allowHttp: Boolean = false, val headers: Map<String, String> = emptyMap(),
    val description: String = "", val seeds: Int? = null
) {
    val sourceId: String get() = digest("$provider|$label|${url.orEmpty()}|${magnet.orEmpty()}|${fileIndex ?: -1}")
    val isTorrent: Boolean get() = url == null && !magnet.isNullOrBlank()
    val isDirect: Boolean get() = !url.isNullOrBlank()
}

@Serializable
internal data class Shelf(val id: String, val name: String, val kind: Kind, val titles: List<Title>,
                          val nextOffset: Int? = null)

internal fun isPositionWatched(position: Long, duration: Long?): Boolean {
    if (duration == null || duration <= 0L || position < 1_000L) return false
    return duration - position < 60_000L || (duration >= 300_000L && position * 100L >= duration * 95L)
}

@Serializable
internal data class Resume(
    val title: Title, val episode: Episode?, val position: Long, val updated: Long,
    val duration: Long? = null, val source: Source? = null,
    val subtitleUrl: String? = null, val subtitleLanguage: String? = null, val subtitleDelayMs: Long = 0L,
    val ended: Boolean = false,
    val subtitleMode: String? = null,
    val subtitleLabel: String? = null,
    val subtitleTrackIndex: Int? = null
) {
    val key get() = playbackKey(title, episode)
    val isWatched get() = ended || isPositionWatched(position, duration)
    val canResume get() = !isWatched && position >= 1_000L
    val effectiveSubtitleMode: String?
        get() = subtitleMode ?: if (!subtitleUrl.isNullOrBlank()) "external" else null
}

@Serializable
internal data class RecentChannel(val id: String, val updated: Long)

internal fun latestResumes(progress: List<Resume>): List<Resume> = progress.asSequence()
    .filter { it.isWatched || it.position >= 1_000L }
    .sortedByDescending(Resume::updated)
    .distinctBy { it.title.key }
    .filter(Resume::canResume)
    .toList()

internal fun latestTitleActivity(progress: List<Resume>, titleKey: String): Resume? = progress.asSequence()
    .filter { it.title.key == titleKey && (it.isWatched || it.position >= 1_000L) }
    .maxByOrNull(Resume::updated)

internal fun nextEpisodeAfter(episodes: List<Episode>, current: Episode?): Episode? {
    if (current == null || episodes.isEmpty()) return null
    val idx = episodes.indexOfFirst { it.id == current.id }
    if (idx >= 0) return episodes.getOrNull(idx + 1)
    if (current.season != null && current.number != null) {
        val byNumber = episodes.indexOfFirst { it.season == current.season && it.number == current.number }
        if (byNumber >= 0) return episodes.getOrNull(byNumber + 1)
    }
    return null
}

internal fun episodeShortLabel(episode: Episode): String = when {
    episode.season != null && episode.number != null -> "S${episode.season}, E${episode.number}"
    episode.number != null -> "E${episode.number}"
    else -> episode.name
}

internal data class PlayRequest(val title: Title, val episode: Episode?, val source: Source,
                                val resume: Long, val token: Long = System.nanoTime())

internal fun playbackKey(title: Title, episode: Episode?) = "${title.key}/${episode?.id.orEmpty()}"
internal fun Kind.stremioType() = if (this == Kind.SERIES) "series" else "movie"
internal fun kindFor(type: String) = when (type) { "movie" -> Kind.MOVIE; "series" -> Kind.SERIES; else -> null }

private val HEX_CHARS = "0123456789abcdef".toCharArray()
private val sha256Digest = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

internal fun playlistDisplayName(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed == STARTER_IPTV) return "IPTV.org"
    val parsed = trimmed.httpUrl() ?: return trimmed
    val host = parsed.host
    val file = parsed.pathSegments.lastOrNull { it.isNotBlank() }.orEmpty()
    val generic = file.lowercase() in setOf("index.m3u", "index.m3u8", "playlist.m3u", "playlist.m3u8", "get.php")
    return if (file.isNotBlank() && !generic) "$file · $host" else host
}

internal fun digest(value: String): String {
    val md = sha256Digest.get() ?: MessageDigest.getInstance("SHA-256")
    md.reset()
    val hash = md.digest(value.toByteArray())
    val chars = CharArray(32)
    for (i in 0 until 16) {
        val b = hash[i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[b ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
    }
    return String(chars)
}
