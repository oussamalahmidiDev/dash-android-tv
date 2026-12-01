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

internal fun sourceQuality(source: Source): String? {
    val value = qualityPattern.find(source.label + " " + source.description)?.value?.lowercase(Locale.ROOT)
    return if (value == "2160p" || value == "4k") "4K" else value
}

internal fun Source.seedCount(): Int? = seeds?.takeIf { it >= 0 }
    ?: seedPattern.find("$label $description")?.groupValues?.drop(1)
        ?.firstOrNull(String::isNotEmpty)?.replace(",", "")?.toIntOrNull()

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
