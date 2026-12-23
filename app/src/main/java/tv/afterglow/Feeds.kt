package tv.afterglow

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream

internal class FeedError(message: String) : IOException(message)

internal fun String.httpUrl(): HttpUrl? =
    trim().toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

internal class BoundedInput(input: InputStream, private var remaining: Long) : FilterInputStream(input) {
    override fun read(): Int {
        val byte = super.read()
        if (byte >= 0 && --remaining < 0) throw FeedError("This feed exceeds the import limit.")
        return byte
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, minOf(length.toLong(), remaining + 1).toInt())
        if (count > 0) remaining -= count
        if (remaining < 0) throw FeedError("This feed exceeds the import limit.")
        return count
    }
}

internal fun openFeed(input: InputStream, limit: Long): InputStream {
    val buffered = BufferedInputStream(input)
    buffered.mark(2)
    val gzip = buffered.read() == 0x1f && buffered.read() == 0x8b
    buffered.reset()
    return BoundedInput(if (gzip) GZIPInputStream(buffered) else buffered, limit)
}

private val attributes = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")
private val episodePattern = Regex("""^(.+?)[\s._-]+S(\d{1,3})E(\d{1,4})(?!\d)[\s._:-]*(.*)$""", RegexOption.IGNORE_CASE)
private val dotUnderscoreRegex = Regex("[._]+")
internal const val OTHER_GROUP = "Other channels"

private val blockedM3uHeaders = setOf("host", "content-length", "connection", "transfer-encoding")

private fun sanitizeM3uHeader(name: String, rawValue: String): Pair<String, String>? {
    val cleanName = name.trim()
    val cleanValue = rawValue.trim()
    if (cleanName.isEmpty() || cleanValue.isEmpty()) return null
    if (cleanName.lowercase(Locale.ROOT) in blockedM3uHeaders) return null
    if (cleanName.any { it == '\r' || it == '\n' } || cleanValue.any { it == '\r' || it == '\n' }) return null
    return cleanName to cleanValue
}

private fun canonicalM3uHeaderName(rawKey: String): String? = when (rawKey.trim().lowercase(Locale.ROOT)) {
    "http-referrer", "http-referer", "referrer", "referer" -> "Referer"
    "http-user-agent", "user-agent" -> "User-Agent"
    "http-origin", "origin" -> "Origin"
    else -> null
}

private fun decodePipeHeaderValue(value: String): String = try {
    java.net.URLDecoder.decode(value, "UTF-8")
} catch (_: Exception) {
    value
}

internal fun parseM3u(reader: Reader, base: HttpUrl): List<FeedEntry> {
    data class Pending(
        val name: String,
        val attrs: Map<String, String>,
        val group: String = "",
        val headers: Map<String, String> = emptyMap()
    )
    var pending: Pending? = null
    var header = false
    val found = linkedMapOf<String, FeedEntry>()
    reader.buffered().lineSequence().forEach { raw ->
        val line = raw.trim().removePrefix("\uFEFF")
        if (line.isEmpty()) return@forEach
        if (!header) {
            if (!line.startsWith("#EXTM3U")) throw FeedError("The playlist is missing its M3U header.")
            header = true
            return@forEach
        }
        when {
            line.startsWith("#EXTINF:", true) -> {
                var quote: Char? = null
                val comma = line.indexOfFirst { ch ->
                    if (ch == quote) quote = null
                    else if (quote == null && (ch == '"' || ch == '\'')) quote = ch
                    ch == ',' && quote == null
                }
                val attrs = attributes.findAll(line.substringBeforeIndex(comma)).associate {
                    it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()
                }
                val name = (if (comma >= 0) line.substring(comma + 1).trim() else "")
                    .ifEmpty { attrs["tvg-name"].orEmpty() }
                val attrHeaders = buildMap {
                    attrs.forEach { (k, v) ->
                        val canonical = canonicalM3uHeaderName(k) ?: return@forEach
                        sanitizeM3uHeader(canonical, v)?.let { (hn, hv) -> put(hn, hv) }
                    }
                }
                pending = Pending(name, attrs, headers = attrHeaders)
            }
            line.startsWith("#EXTGRP:", true) -> pending = pending?.copy(group = line.substringAfter(':').trim())
            line.startsWith("#EXTVLCOPT:", true) -> {
                val opt = line.substringAfter(':').trim()
                val eq = opt.indexOf('=')
                if (eq > 0 && pending != null) {
                    val canonical = canonicalM3uHeaderName(opt.substring(0, eq))
                    if (canonical != null) {
                        sanitizeM3uHeader(canonical, opt.substring(eq + 1))?.let { (hn, hv) ->
                            pending = pending?.copy(headers = pending!!.headers + (hn to hv))
                        }
                    }
                }
            }
            line.startsWith("#") -> Unit
            else -> {
                val entry = pending
                pending = null
                if (entry == null || entry.name.isBlank()) return@forEach
                val pipeIdx = line.indexOf('|')
                val rawStreamUrl = if (pipeIdx > 0) line.substring(0, pipeIdx).trim() else line
                val pipeHeaders = if (pipeIdx > 0) {
                    buildMap {
                        line.substring(pipeIdx + 1).split('&').forEach { pair ->
                            val eq = pair.indexOf('=')
                            if (eq > 0) {
                                val canonical = canonicalM3uHeaderName(pair.substring(0, eq)) ?: return@forEach
                                val decoded = decodePipeHeaderValue(pair.substring(eq + 1))
                                sanitizeM3uHeader(canonical, decoded)?.let { (hn, hv) -> put(hn, hv) }
                            }
                        }
                    }
                } else emptyMap()
                val url = base.resolve(rawStreamUrl)?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
                    ?: return@forEach
                val group = entry.attrs["group-title"].orEmpty().ifBlank { entry.group.ifBlank { OTHER_GROUP } }
                val channel = entry.attrs["tvg-id"].orEmpty().trim()
                val id = digest("$group\u0000${entry.name}\u0000$channel\u0000${url.host}${url.encodedPath.substringAfterLast('/')}")
                val logo = entry.attrs["tvg-logo"].orEmpty().takeIf(String::isNotBlank)
                    ?.let(base::resolve)?.toString().orEmpty()
                val mergedHeaders = entry.headers + pipeHeaders
                found[id] = FeedEntry(id, entry.name, url.toString(), group, channel, logo, guessMime(url), mergedHeaders)
                if (found.size > 100_000) throw FeedError("The playlist exceeds 100,000 entries.")
            }
        }
    }
    if (found.isEmpty()) throw FeedError("The playlist has no playable entries.")
    return found.values.toList()
}

private fun String.substringBeforeIndex(index: Int): String = if (index < 0) this else substring(0, index)

internal fun guessMime(url: HttpUrl): String? = when (url.encodedPath.substringAfterLast('.').lowercase(Locale.ROOT)) {
    "m3u8" -> "application/x-mpegURL"
    "mpd" -> "application/dash+xml"
    "ts", "mts", "m2ts" -> "video/mp2t"
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    else -> when (url.queryParameter("output")?.lowercase(Locale.ROOT)) {
        "m3u8", "hls" -> "application/x-mpegURL"
        "ts", "mpegts" -> "video/mp2t"
        else -> null
    }
}

internal fun playlistTitles(source: Playlist, entries: List<FeedEntry>): List<Title> =
    playlistTitles(source.groups, entries) { source.allowHttp }

internal fun playlistTitles(
    groups: Map<String, Kind>,
    entries: List<FeedEntry>,
    allowHttp: (String) -> Boolean = { false }
): List<Title> {
    val episodes = linkedMapOf<Pair<String, String>, MutableList<Pair<FeedEntry, Episode>>>()
    val showNames = mutableMapOf<Pair<String, String>, String>()
    val singles = mutableListOf<Title>()
    for (entry in entries) {
        val kind = groups[entry.group] ?: Kind.LIVE
        if (kind == Kind.HIDDEN) continue
        val match = episodePattern.matchEntire(entry.title).takeIf { kind == Kind.SERIES }
        if (match == null) {
            val standalone = if (kind == Kind.SERIES) listOf(Episode(entry.id, entry.title)) else emptyList()
            singles += Title("iptv:${entry.id}", kind, entry.title, entry.image, provider = "IPTV",
                group = entry.group, episodes = standalone, allowHttp = allowHttp(entry.id), iptv = true)
        } else {
            val (show, season, number, label) = match.destructured
            val displayName = show.replace(dotUnderscoreRegex, " ").trim()
            val key = entry.group to displayName.lowercase(Locale.ROOT)
            showNames.putIfAbsent(key, displayName)
            val episode = Episode(entry.id, label.ifBlank { "Episode ${number.toInt()}" }, season.toInt(), number.toInt())
            episodes.getOrPut(key) { mutableListOf() }.add(entry to episode)
        }
    }
    return singles + episodes.map { (key, items) ->
        val (group, normalized) = key
        val name = showNames.getValue(key)
        val allowAnyHttp = items.any { allowHttp(it.first.id) }
        Title("iptv-show:${digest("$group/$normalized")}", Kind.SERIES, name,
            items.firstNotNullOfOrNull { it.first.image.takeIf(String::isNotEmpty) }.orEmpty(),
            provider = "IPTV", group = group, allowHttp = allowAnyHttp,
            episodes = items.map { it.second }.sortedWith(compareBy({ it.season }, { it.number })), iptv = true)
    }
}

private val xmlTime = DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
private val xmlZone = Regex("[+-]\\d{4}")

internal fun xmlTimestamp(value: String?): Long? {
    if (value == null) return null
    val trimmed = value.trim()
    val spaceIdx = trimmed.indexOf(' ')
    val clock = if (spaceIdx >= 0) trimmed.substring(0, spaceIdx) else trimmed
    val len = clock.length
    if (len != 12 && len != 14) return null
    val zoneStr = if (spaceIdx >= 0) trimmed.substring(spaceIdx).trim() else null
    if (zoneStr != null && zoneStr != "Z" && zoneStr != "UTC" && zoneStr != "GMT" && !xmlZone.matches(zoneStr)) return null
    return try {
        val offset = if (zoneStr != null && xmlZone.matches(zoneStr)) ZoneOffset.of(zoneStr) else ZoneOffset.UTC
        val padded = if (len == 12) clock + "00" else clock
        LocalDateTime.parse(padded, xmlTime).toInstant(offset).toEpochMilli()
    } catch (_: Exception) {
        null
    }
}

internal fun parseXmltv(
    input: InputStream, channels: Set<String>, now: Long = Instant.now().toEpochMilli()
): List<Program> {
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    }
    parser.setInput(input, null)
    var event = parser.eventType
    var root = false
    var depth = -1
    var channel = ""
    var title = ""
    var start = 0L
    var end = 0L
    val programs = mutableListOf<Program>()
    val lower = now - 12 * 3_600_000L
    val upper = now + 7 * 86_400_000L
    while (event != XmlPullParser.END_DOCUMENT) {
        if (event == XmlPullParser.START_TAG) {
            if (parser.depth == 1) {
                if (parser.name != "tv") throw FeedError("The guide is not an XMLTV document.")
                root = true
            }
            if (parser.name == "programme" && parser.depth == 2) {
                val id = parser.getAttributeValue(null, "channel").orEmpty()
                val from = xmlTimestamp(parser.getAttributeValue(null, "start"))
                val to = xmlTimestamp(parser.getAttributeValue(null, "stop"))
                if (id in channels && from != null && to != null && from < to && to > lower && from < upper) {
                    depth = parser.depth
                    channel = id
                    start = from
                    end = to
                    title = ""
                }
            }
            if (depth > 0 && parser.depth == depth + 1 && parser.name == "title" && title.isEmpty()) {
                title = parser.nextText().trim().take(400)
            }
        }
        if (event == XmlPullParser.END_TAG && parser.depth == depth && parser.name == "programme") {
            if (title.isNotBlank()) programs += Program(channel, start, end, title)
            depth = -1
            if (programs.size > 180_000) throw FeedError("The guide exceeds the programme limit.")
        }
        event = parser.next()
    }
    if (!root) throw FeedError("The guide is not an XMLTV document.")
    return programs.distinct().sortedBy(Program::start)
}
