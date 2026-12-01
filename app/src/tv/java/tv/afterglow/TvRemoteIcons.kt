package tv.afterglow

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
