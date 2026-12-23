package tv.afterglow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceDetails(
    source: Source,
    onPlay: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    close: () -> Unit
) {
    val size = remember(source) { source.fileSize() }
    val origin = remember(source) { source.originName() }
    val seeds = remember(source) { source.seedCount() }
    val hasSubs = remember(source) { source.hasSubtitles() }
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
                    Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Heading(source.cleanedReleaseTitle().ifBlank { source.label }, size = 16)
                    Muted("Provider · ${source.provider}")
                    Muted("Quality · ${sourceQuality(source) ?: "Unspecified"}")
                    if (size != null) Muted("Size · $size")
                    if (origin != null) Muted("Origin · $origin")
                    if (source.url != null) Muted("Type · Direct stream")
                    else Muted("Type · Torrent · ${seeds?.let { "$it seeds" } ?: "Seed count unavailable"}")
                    if (hasSubs) Muted("Subtitles · Included / CC hint")
                    if (source.description.isNotBlank() && source.description != source.label) {
                        Muted(source.description, size = 12)
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (onPlay != null) {
                        PhoneAction("Play", TvGlyph.PLAY, primary = true) {
                            close()
                            onPlay()
                        }
                    }
                    if (onDownload != null) {
                        PhoneAction("Download", TvGlyph.DOWNLOAD) {
                            close()
                            onDownload()
                        }
                    }
                    PhoneAction("Close", TvGlyph.CLOSE, primary = onPlay == null, onClick = close)
                }
            }
        }
    }
}
