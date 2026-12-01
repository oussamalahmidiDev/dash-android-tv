package tv.afterglow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun WelcomeSetup(model: AfterglowViewModel) {
    var iptv by rememberSaveable { mutableStateOf(false) }
    var torrentio by rememberSaveable { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Brand()
                Heading("Welcome to DASH", size = 32)
                Muted("Choose what you’d like to watch. You can add more sources later in Settings.", size = 15)
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF121316), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Heading("Your sources", size = 20)
                SetupSource("Cinemeta", "Browse and search for movies and series.", TvGlyph.MOVIES, "Included", enabled = false)
                HorizontalDivider(color = Slate)
                SetupSource(
                    "IPTV.org",
                    "Watch public live TV channels.",
                    TvGlyph.LIVE,
                    if (iptv) "Selected" else "Optional",
                    enabled = !model.busy,
                    selected = iptv
                ) { iptv = !iptv }
                HorizontalDivider(color = Slate)
                SetupSource(
                    "Torrentio",
                    "Find more sources for movies and series.",
                    TvGlyph.LINK,
                    if (torrentio) "Selected" else "Optional",
                    enabled = !model.busy,
                    selected = torrentio
                ) { torrentio = !torrentio }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PhoneAction(
                    "Continue",
                    TvGlyph.NEXT,
                    Modifier.fillMaxWidth(),
                    enabled = !model.busy,
                    primary = true
                ) {
                    model.finishSetup(iptv, torrentio)
                }
                PhoneAction(
                    "Skip optional sources",
                    TvGlyph.NEXT,
                    Modifier.fillMaxWidth(),
                    enabled = !model.busy
                ) {
                    model.finishSetup(false, false)
                }
            }
            if (model.busy) Muted("Setting up your sources…")
            model.setupErrors.forEach { Muted(it) }
            model.notice?.let { Muted(it) }
        }
    }
}

@Composable
private fun SetupSource(
    name: String,
    description: String,
    icon: TvGlyph,
    status: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val content: @Composable () -> Unit = {
        val bg = if (selected) Porcelain.copy(alpha = 0.10f) else Color.Transparent
        Row(
            Modifier
                .fillMaxWidth()
                .background(bg, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Glyph(icon, Porcelain, Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, color = Porcelain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(description, color = Fog, fontSize = 13.sp, lineHeight = 18.sp)
            }
            Row(
                Modifier
                    .background(
                        if (selected) Porcelain else Slate,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val pillTint = if (selected) Ink else Fog
                Text(status, color = pillTint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Glyph(if (status == "Optional") TvGlyph.ADD else TvGlyph.CHECK, pillTint, Modifier.size(14.dp))
            }
        }
    }
    if (onClick == null) {
        content()
    } else {
        Surface(
            onClick = onClick,
            enabled = enabled,
            color = Color.Transparent,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().semantics {
                role = Role.Button
                stateDescription = status
            }
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConfirmDashAction(
    title: String,
    explanation: String,
    keepLabel: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(horizontal = 20.dp),
            shape = RoundedCornerShape(20.dp),
            color = Slate,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
        ) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Heading(title, size = 21)
                Muted(explanation, size = 14)
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PhoneAction(keepLabel, TvGlyph.BACK, primary = true, onClick = onDismiss)
                    PhoneAction(confirmLabel, TvGlyph.TRASH, onClick = onConfirm)
                }
            }
        }
    }
}
