package tv.afterglow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun SourceDetails(source: Source, onPlay: (() -> Unit)? = null, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 20.dp),
            shape = RoundedCornerShape(20.dp),
            color = Slate,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Heading("Source details", size = 21)
                Column(
                    Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Heading(source.label, size = 16)
                    Muted("Provider · ${source.provider}")
                    Muted("Quality · ${sourceQuality(source) ?: "Unspecified"}")
                    if (source.url != null) Muted("Direct stream")
                    else Muted("Torrent · ${source.seedCount()?.let { "$it seeds" } ?: "Seed count unavailable"}")
                    if (source.description.isNotBlank() && source.description != source.label) {
                        Muted(source.description)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onPlay != null) {
                        PhoneAction("Play", TvGlyph.PLAY, primary = true) {
                            close()
                            onPlay()
                        }
                    }
                    PhoneAction("Close", TvGlyph.CLOSE, primary = onPlay == null, onClick = close)
                }
            }
        }
    }
}
