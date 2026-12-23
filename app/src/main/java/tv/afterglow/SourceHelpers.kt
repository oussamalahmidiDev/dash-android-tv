package tv.afterglow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

private val qualityPattern = Regex("""\b(4k|2160p|1440p|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)
private val seedPattern = Regex(
    """(?:\b(?:seeds?|seeders?)\s*[:=]?\s*|👤\s*)([0-9]+(?:,[0-9]{3})*)|\b([0-9]+(?:,[0-9]{3})*)\s+(?:seeds?|seeders?)\b""",
    RegexOption.IGNORE_CASE
)
private val sizePattern = Regex("""\b(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|TiB|GiB|MiB)\b""", RegexOption.IGNORE_CASE)
private val sourcePrefixPattern = Regex("""(?:🛰️?\s*)?\bSource\s*:\s*([^|\n•]+)""", RegexOption.IGNORE_CASE)
private val trackerGearPattern = Regex("""(?:⚙️?|🔍)\s*([^\n|•💾👤🌐🔍⚙️📝🎧]+)""")
private val subtitleHintPattern = Regex(
    """📝\s*Subtitles?|\bSubtitles?\s*:|\b(?:Multi[- ]?Sub(?:s|titles)?|HardSub|SoftSub|EngSub|Subbed|Closed\s*Captions?|CC)\b""",
    RegexOption.IGNORE_CASE
)
private val infoHashPattern = Regex("""xt=urn:btih:([0-9a-fA-F]{40}|[A-Za-z2-7]{32})""", RegexOption.IGNORE_CASE)
private val metadataInlineStripPattern = Regex(
    """(?:👤|💾|⚙️?|🔍|🛰️?|📝|🎧|🌐|🇬🇧|🇺🇸|🇫🇷|🇪🇸|🇩🇪|🇮🇹|🇵🇹|🇷🇺|🇮🇳|🇦🇪|🇲🇦|🇸🇦|🇯🇵|🇰🇷|🇨🇳|🇧🇷|🇵🇱|🇳🇱|🇹🇷|⭐).*$"""
)
private val sourceMetaPrefixPattern = Regex(
    """\b(?:Source|Seeds?|Seeders?|Size|Subtitles?)\s*:.*$""",
    RegexOption.IGNORE_CASE
)

internal fun sourceQuality(source: Source): String? {
    val value = qualityPattern.find(source.label + " " + source.description)?.value?.lowercase(Locale.ROOT)
    return if (value == "2160p" || value == "4k") "4K" else value
}

internal fun Source.seedCount(): Int? = seeds?.takeIf { it >= 0 }
    ?: seedPattern.find("$label $description")?.groupValues?.drop(1)
        ?.firstOrNull(String::isNotEmpty)?.replace(",", "")?.toIntOrNull()

internal fun Source.fileSize(): String? {
    val match = sizePattern.find("$description $label") ?: return null
    val amount = match.groupValues[1].replace(',', '.')
    val unit = when (match.groupValues[2].uppercase(Locale.ROOT)) {
        "TIB", "TB" -> "TB"
        "GIB", "GB" -> "GB"
        else -> "MB"
    }
    return "$amount $unit"
}

internal fun Source.fileSizeBytes(): Long? {
    val match = sizePattern.find("$description $label") ?: return null
    val amount = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val multiplier = when (match.groupValues[2].uppercase(Locale.ROOT)) {
        "TIB", "TB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
        "GIB", "GB" -> 1024.0 * 1024.0 * 1024.0
        else -> 1024.0 * 1024.0
    }
    return (amount * multiplier).toLong()
}

internal enum class SourceSortMode(val label: String) {
    DEFAULT("Best"),
    SEEDS("Seeds"),
    SIZE("Size")
}

internal fun filterAndSortSources(
    sources: List<Source>,
    qualityFilter: String? = null,
    ccOnly: Boolean = false,
    sortMode: SourceSortMode = SourceSortMode.DEFAULT
): List<Source> {
    val filtered = sources.filter { source ->
        val matchesQuality = qualityFilter == null ||
            sourceQuality(source)?.equals(qualityFilter, ignoreCase = true) == true
        val matchesCc = !ccOnly || source.hasSubtitles()
        matchesQuality && matchesCc
    }
    return when (sortMode) {
        SourceSortMode.DEFAULT -> filtered
        SourceSortMode.SEEDS -> filtered.sortedWith(
            compareByDescending<Source> { it.seedCount() ?: -1 }
                .thenByDescending { it.url != null }
        )
        SourceSortMode.SIZE -> filtered.sortedByDescending { it.fileSizeBytes() ?: -1L }
    }
}

private fun cleanOriginText(raw: String?): String? {
    val cleaned = raw
        ?.replace(Regex("""[\uFE0F\u200D]"""), "")
        ?.trim(' ', '·', '•', '|', '-', ':', '\t', '\r', '\n')
        ?.takeIf { it.isNotBlank() && !qualityPattern.matches(it) }
    return cleaned
}

internal fun Source.originName(): String? {
    sourcePrefixPattern.find(description)?.groupValues?.getOrNull(1)?.let(::cleanOriginText)?.let { return it }
    trackerGearPattern.find(description)?.groupValues?.getOrNull(1)?.let(::cleanOriginText)?.let { return it }
    if (label.contains("•")) {
        cleanOriginText(label.substringAfter("•"))?.let { return it }
    }
    return null
}

internal fun Source.hasSubtitles(): Boolean =
    subtitles.isNotEmpty() || subtitleHintPattern.containsMatchIn("$label $description")

internal fun Source.cleanedReleaseTitle(): String {
    val cleanLines = description
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line ->
            val stripped = sourceMetaPrefixPattern.replace(
                metadataInlineStripPattern.replace(line, ""),
                ""
            ).trim(' ', '·', '•', '|', '-', '/', '\t')
            stripped.takeIf(String::isNotEmpty)
        }
        .toList()
    return if (cleanLines.size >= 2) cleanLines.last() else cleanLines.firstOrNull().orEmpty()
}

internal fun Source.extraLabelTags(): String {
    val q = sourceQuality(this)?.lowercase(Locale.ROOT)
    return label
        .split('·', '•', '|', '\n')
        .map { it.trim() }
        .filter { token ->
            if (token.isEmpty()) return@filter false
            val lower = token.lowercase(Locale.ROOT)
            if (lower == provider.lowercase(Locale.ROOT)) return@filter false
            if (q != null && (lower == q || (q == "4k" && lower == "2160p"))) return@filter false
            if (lower == "direct stream" || lower == "torrent") return@filter false
            true
        }
        .joinToString(" · ")
}

private fun String.magnetInfoHash(): String? =
    infoHashPattern.find(this)?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)

internal fun Source.matchesSavedSource(saved: Source?): Boolean {
    if (saved == null) return false
    if (this == saved) return true
    if (magnet != null && saved.magnet != null) {
        val hash = magnet.magnetInfoHash()
        val savedHash = saved.magnet.magnetInfoHash()
        if (hash != null && hash == savedHash && fileIndex == saved.fileIndex) return true
    }
    if (url != null && saved.url != null) {
        if (url == saved.url) return true
        if (provider.equals(saved.provider, ignoreCase = true) &&
            label == saved.label &&
            originName() == saved.originName() &&
            fileSize() == saved.fileSize()
        ) return true
    }
    return false
}

@Composable
internal fun SourceHealthDot(source: Source, inverted: Boolean = false) {
    val count = remember(source) { source.seedCount() }
    val (label, tint) = when {
        source.url != null -> "Direct stream" to if (inverted) Color(0xFF536170) else Fog
        count == null -> "Seed count unavailable" to if (inverted) Color(0xFF536170) else Fog
        count >= 50 -> "Very good seed availability" to if (inverted) Color(0xFF197744) else Color(0xFF6BD99A)
        count >= 10 -> "Medium seed availability" to if (inverted) Color(0xFFA74C08) else Color(0xFFFFAB66)
        else -> "Low seed availability" to if (inverted) Color(0xFFBC3046) else Color(0xFFFF7888)
    }
    Box(Modifier.size(8.dp).background(tint, CircleShape).semantics { contentDescription = label })
}
