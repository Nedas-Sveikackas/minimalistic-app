package lt.stillhome.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* Small controls in the home card language (H palette), shared by the weekly review and Settings. */

/** Pill choices that share one row evenly (days, modes). Selected = white fill, black text. */
@Composable
fun PillChoices(options: List<String>, selected: String?, size: Int = 15, onPick: (String) -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o ->
            val on = o == selected
            Box(Modifier.weight(1f).height(48.dp).clip(CircleShape).background(if (on) H.Ink else H.Track)
                .selectable(on, role = Role.RadioButton) { onPick(o) }, contentAlignment = Alignment.Center) {
                Tx(o, size.sp, if (on) H.Bg else H.Sub, FontWeight.Medium)
            }
        }
    }

/** 1-10 as two rows of five pills. */
@Composable
fun ScoreChips(v: Int, set: (Int) -> Unit) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    (1..10).chunked(5).forEach { row -> PillChoices(row.map { "$it" }, if (v > 0) "$v" else null, 16) { set(it.toInt()) } }
}

/** Small x that removes a row (48 dp target). */
@Composable
fun RemoveX(onClick: () -> Unit) =
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "Remove" },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(11.dp)) {
            val sw = 1.8.dp.toPx()
            drawLine(H.Sub, Offset(0f, 0f), Offset(size.width, size.height), sw, StrokeCap.Round)
            drawLine(H.Sub, Offset(size.width, 0f), Offset(0f, size.height), sw, StrokeCap.Round)
        }
    }

/** Round white + button (Add). */
@Composable
fun PlusBtn(enabled: Boolean, onClick: () -> Unit) =
    Box(Modifier.size(48.dp).clip(CircleShape).background(if (enabled) H.Ink else H.Track)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = "Add" },
        contentAlignment = Alignment.Center) {
        val c = if (enabled) H.Bg else H.Sub
        Canvas(Modifier.size(14.dp)) {
            val sw = 2.dp.toPx()
            drawLine(c, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), sw, StrokeCap.Round)
            drawLine(c, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), sw, StrokeCap.Round)
        }
    }

/** Full-width white pill (Done). Disabled = dark, dim text. */
@Composable
fun WideBtn(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Box(Modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(if (enabled) H.Ink else H.Track)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Tx(text, 17.sp, if (enabled) H.Bg else H.Sub, FontWeight.SemiBold)
    }

/** Small outlined pill (Skip, Start): 48 dp tall. */
@Composable
fun SmallBtn(text: String, onClick: () -> Unit) =
    Box(Modifier.heightIn(min = 48.dp).clip(CircleShape).border(1.5.dp, Color(0xFF3A3A3A), CircleShape)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Tx(text, 15.sp, H.Ink, FontWeight.Medium)
    }
