package tv.afterglow

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class TvGlyph(val data: String, val filled: Boolean = false, val numeral: String? = null) {
    HOME("M3 10.5 12 3 21 10.5V21H15V14H9V21H3Z"),
    SEARCH("M20.5 20.5 16 16M18 10.5A7.5 7.5 0 1 1 3 10.5A7.5 7.5 0 1 1 18 10.5Z"),
    MOVIES("M3 7H21V20H3ZM3 7 6 3H21L18 7M9 3 6 7M15 3 12 7M3 11H21"),
    SERIES("M5 5H19M7 2H17M3 8H21V21H3ZM10 11 16 14.5 10 18Z"),
    LIVE("M3 7H21V19H3ZM8 22H16M8 2 12 7 16 2"),
    SETTINGS("M10 3H14L14.5 6 17 7.5 20 6.5 22 10 19.5 12 19.5 14 22 16 20 19.5 17 18.5 14.5 20 14 22H10L9.5 20 7 18.5 4 19.5 2 16 4.5 14V12L2 10 4 6.5 7 7.5 9.5 6ZM15 12.5A3 3 0 1 1 9 12.5A3 3 0 1 1 15 12.5Z"),
    BACK("M19 12H5M11 6 5 12 11 18"),
    CHEVRON_LEFT("M14.5 5.5 9.2 10.8Q8 12 9.2 13.2L14.5 18.5"),
    NEXT("M9.5 5.5 14.8 10.8Q16 12 14.8 13.2L9.5 18.5"),
    SKIP_NEXT("M4.5 7.1Q4.5 5.5 5.84 6.37L13.16 11.13Q14.5 12 13.16 12.87L5.84 17.63Q4.5 18.5 4.5 16.9ZM18.5 6V18"),
    PLAY("M6.5 6.5Q6.5 4.5 8.23 5.5L17.77 11Q19.5 12 17.77 13L8.23 18.5Q6.5 19.5 6.5 17.5Z"),
    PAUSE("M6 7A2 2 0 0 1 10 7V17A2 2 0 0 1 6 17ZM14 7A2 2 0 0 1 18 7V17A2 2 0 0 1 14 17Z"),
    REWIND("M8 3 4 7 8 11M4 7H13A7 7 0 1 1 7.5 18.3", numeral = "10"),
    FORWARD("M16 3 20 7 16 11M20 7H11A7 7 0 1 0 16.5 18.3", numeral = "30"),
    AUDIO("M3 10H7L12 6V18L7 14H3ZM15 9A4.2 4.2 0 0 1 15 15M18 6A8 8 0 0 1 18 18"),
    AUDIO_TRACKS("M4 10V14M8 7V17M12 4.5V19.5M16 7V17M20 10V14"),
    MINIMIZE("M5.5 4.5H18.5Q21 4.5 21 7V17Q21 19.5 18.5 19.5H5.5Q3 19.5 3 17V7Q3 4.5 5.5 4.5ZM13 12H17Q18.5 12 18.5 13.5V15.5Q18.5 17 17 17H13Q11.5 17 11.5 15.5V13.5Q11.5 12 13 12Z"),
    EXPAND("M14.5 4.5H18Q19.5 4.5 19.5 6V9.5M19 5 13.5 10.5M9.5 19.5H6Q4.5 19.5 4.5 18V14.5M5 19 10.5 13.5"),
    SUBTITLES("M5.5 5H18.5Q21 5 21 7.5V16.5Q21 19 18.5 19H5.5Q3 19 3 16.5V7.5Q3 5 5.5 5ZM6.5 11H10.5M13.5 11H17.5M6.5 14.5H13.5M16.5 14.5H17.5"),
    RETRY("M19.5 9.5A7.5 7.5 0 1 0 19 15M19.5 4.5V8.5Q19.5 9.5 18.5 9.5H14.5"),
    CHECK("M5.5 12.5 9.5 16.5Q10 17 10.5 16.5L18.5 7.5"),
    CLOSE("M7 7 17 17M17 7 7 17"),
    REMOVE("M5 12H19"),
    ADD("M12 5V19M5 12H19"),
    GRID("M5.8 4H8.2Q10 4 10 5.8V8.2Q10 10 8.2 10H5.8Q4 10 4 8.2V5.8Q4 4 5.8 4ZM15.8 4H18.2Q20 4 20 5.8V8.2Q20 10 18.2 10H15.8Q14 10 14 8.2V5.8Q14 4 15.8 4ZM5.8 14H8.2Q10 14 10 15.8V18.2Q10 20 8.2 20H5.8Q4 20 4 18.2V15.8Q4 14 5.8 14ZM15.8 14H18.2Q20 14 20 15.8V18.2Q20 20 18.2 20H15.8Q14 20 14 18.2V15.8Q14 14 15.8 14Z"),
    FOLDER("M3 6H9L11 8H21V19H3Z"),
    STAR("M12 3 14.7 8.7 21 9.6 16.5 14 17.5 20.5 12 17.4 6.5 20.5 7.5 14 3 9.6 9.3 8.7Z"),
    STAR_FILLED("M12 3 14.7 8.7 21 9.6 16.5 14 17.5 20.5 12 17.4 6.5 20.5 7.5 14 3 9.6 9.3 8.7Z", filled = true),
    DOWNLOAD("M12 3V15M7 10 12 15 17 10M4 15V20H20V15"),
    TRASH("M4 6H20M9 6V3H15V6M6 6L7 21H17L18 6M10 10V17M14 10V17"),
    EYE("M2 12Q12 1 22 12Q12 23 2 12ZM15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12Z"),
    EYE_OFF("M3 3 21 21M10 6Q16 4 22 12Q20 14 18 15.5M6 8Q4 9 2 12Q8 19 15 17.5"),
    LOCK("M5 10H19V21H5ZM8 10V7A4 4 0 0 1 16 7V10M12 14V17"),
    UNLOCK("M5 10H19V21H5ZM8 10V7A4 4 0 0 1 16 7M12 14V17"),
    EDIT("M4 16 16 4 20 8 8 20H4ZM14 6 18 10"),
    LINK("M10 8 13 5A4 4 0 0 1 19 11L16 14M14 16 11 19A4 4 0 0 1 5 13L8 10M8 16 16 8"),
    RADIO("M19 12A7 7 0 1 1 5 12A7 7 0 1 1 19 12Z"),
    CLOCK("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 7V12L15.5 14")
}

@Composable
internal fun Glyph(glyph: TvGlyph, color: Color, modifier: Modifier = Modifier.size(24.dp)) {
    val path = remember(glyph) { PathParser().parsePathString(glyph.data).toPath() }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            scale(size.minDimension / 24f, pivot = Offset.Zero) {
                if (glyph.filled) drawPath(path, color)
                else drawPath(path, color, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        glyph.numeral?.let {
            Text(it, color = color, fontSize = 7.sp, lineHeight = 8.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center).offset(y = 2.dp).clearAndSetSemantics { })
        }
    }
}

@Composable
internal fun IconAction(
    icon: TvGlyph, label: String, id: String, modifier: Modifier = Modifier,
    preferred: Boolean = false, primary: Boolean = false, enabled: Boolean = true,
    onClick: () -> Unit
) {
    val size = if (primary) 52.dp else 44.dp
    RemoteButton(id, modifier.size(size).semantics { contentDescription = label },
        preferred = preferred, enabled = enabled, filled = primary, radius = size.value.toInt() / 2, onClick = onClick) { focused ->
        Box(Modifier.fillMaxSize().background(if (primary || focused) Porcelain else Slate),
            contentAlignment = Alignment.Center) {
            Glyph(icon, if (primary || focused) Ink else Porcelain, Modifier.size(if (primary) 27.dp else 23.dp))
        }
    }
}

/** Rounded icon action that expands to reveal its label while focused. */
@Composable
internal fun ExpandingIconAction(
    icon: TvGlyph,
    label: String,
    id: String,
    modifier: Modifier = Modifier,
    description: String = label,
    preferred: Boolean = false,
    onClick: () -> Unit
) {
    RemoteButton(
        id = id,
        modifier = modifier
            .widthIn(min = 44.dp)
            .height(44.dp)
            .semantics { contentDescription = description },
        preferred = preferred,
        radius = 22,
        onClick = onClick
    ) { focused ->
        val tint = if (focused) Ink else Porcelain
        Row(
            Modifier
                .height(44.dp)
                .widthIn(min = 44.dp)
                .animateContentSize(tween(150))
                .background(if (focused) Porcelain else Slate)
                .padding(horizontal = if (focused) 15.dp else 10.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Glyph(icon, tint, Modifier.size(23.dp))
            if (focused) {
                Spacer(Modifier.width(7.dp))
                Text(
                    label,
                    color = tint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

internal val Kind.glyph get() = when (this) {
    Kind.LIVE -> TvGlyph.LIVE
    Kind.MOVIE -> TvGlyph.MOVIES
    Kind.SERIES -> TvGlyph.SERIES
    Kind.HIDDEN -> TvGlyph.EYE_OFF
}
