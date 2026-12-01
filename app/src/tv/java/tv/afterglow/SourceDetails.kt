package tv.afterglow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale

@Composable
internal fun SourceDetails(source: Source, close: () -> Unit) {
    val memory = remember { FocusMemory() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FocusScope(memory, "source/details") {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 12.dp)
                .background(Slate, RoundedCornerShape(19.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Heading("Source details", size = 23)
                Column(Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Heading(source.label, size = 16)
                    Muted("Provider · ${source.provider}")
                    Muted("Quality · ${sourceQuality(source) ?: "Unspecified"}")
                    if (source.url != null) Muted("Direct stream")
                    else Muted("Torrent · ${source.seedCount()?.let { "$it seeds" } ?: "Seed count unavailable"}")
                    if (source.description.isNotBlank() && source.description != source.label) Muted(source.description)
                }
                Action("Close", TvGlyph.CLOSE, "source/details/close", preferred = true, onClick = close)
            }
        }
    }
}
