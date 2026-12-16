package lt.stillhome.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lt.stillhome.App
import lt.stillhome.core.Clock
import lt.stillhome.core.Rules
import lt.stillhome.core.fmtMmSs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import lt.stillhome.core.WeekReview
import lt.stillhome.core.Weekly
import lt.stillhome.core.fmtDur
import lt.stillhome.data.Store

/*
 * Settings pieces for the pending-change rule and the daily essay. Kept out of SettingsActivity.kt
 * so Settings can be reorganised separately; drop them wherever they belong.
 */

/** "⏳ answer in 43:10" / "⏳ waiting for your answer" for a key with a pending change, else "". */
internal fun pendingMark(key: String): String = Rules.pendingFor(key)?.let {
    val left = Rules.leftMs(it)
    if (Rules.autoApplies(key)) (if (left <= 0) "⏳ unblocking now" else "⏳ unblocks in ${fmtMmSs(left)}")
    else if (left <= 0) "⏳ waiting for your answer" else "⏳ you can answer in ${fmtMmSs(left)}"
} ?: ""

/** Top of Settings: the one pending change with Apply (only once the hour is over) and Cancel. */
@Composable
internal fun PendingBanner(onMessage: (String) -> Unit = {}) {
    val list by remember { App.db.dao().pendingFlow() }.collectAsState(initial = emptyList())
    val c = list.firstOrNull() ?: return
    var now by remember { mutableLongStateOf(Clock.now()) }
    LaunchedEffect(c.id) { while (true) { now = Clock.now(); delay(1000) } }
    val due = Rules.isDue(c, now)
    SetGroup {
        Inner {
            T("Waiting change", 13.sp, Dim)
            T(c.description, 17.sp, White)
            val auto = Rules.autoApplies(c.key)   // app groups apply by themselves after 20 min
            T(when {
                auto -> if (due) "Unblocking now" else "Unblocks by itself in ${fmtMmSs(Rules.leftMs(c, now))}"
                due -> "Waiting for your answer"
                else -> "You can answer in ${fmtMmSs(Rules.leftMs(c, now))}"
            }, 14.sp, Dim)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!auto) MainBtn("Apply", enabled = due) { onMessage(if (Rules.apply(c.id)) "Applied" else "Not yet") }
                MainBtn("Cancel", primary = false) { Rules.cancel(c.id); onMessage("Cancelled") }
            }
        }
    }
}

/** Daily essay on/off. Off is loosening (pending, asked again after 1 h); on applies at once. */
@Composable
internal fun EssayToggle(onMessage: (String) -> Unit = {}) {
    val map by Store.map.collectAsState()
    val pend by remember { App.db.dao().pendingFlow() }.collectAsState(initial = emptyList())   // re-reads pendingMark
    val on = remember(pend, map) { Rules.shown("essay") } != "0"
    val mark = remember(pend, map) { pendingMark("essay") }
    ToggleRow("Daily Essay", sub = mark, on = on, onToggle = {
        if (Rules.undo("essay")) onMessage("Change cancelled")
        else if (on) onMessage(if (Rules.change("essay", "0", "Daily essay → off")) "Daily essay off"
            else "Waiting 1 h, then you'll be asked to confirm")
        else { Rules.change("essay", "1", "Daily essay → on"); onMessage("Daily essay on") }
    })
}

/** Past essays, newest first: date + word count, tap to read the full text. */
@Composable
internal fun EssayHistory() {
    val rows by remember { App.db.dao().essaysFlow() }.collectAsState(initial = emptyList())
    var open by remember { mutableStateOf<Long?>(null) }
    if (rows.isEmpty()) { T("No essays yet.", 14.sp, Dim, Modifier.padding(start = 4.dp)); return }
    SetGroup {
        rows.forEachIndexed { i, r ->
            if (i > 0) SetDivider0()
            ValueRow(r.day, "${r.words} words", sub = r.prompt) { open = if (open == r.id) null else r.id }
            if (open == r.id) Inner { T(r.text, 15.sp, Bright, lineHeight = 22.sp) }
        }
    }
}

/** Past weekly reviews, newest first: one home-style card per week, the 3 scores as a stat row; tap = comments and goals. */
@Composable
internal fun WeekHistory() {
    val rows = remember { Weekly.history() }
    if (rows.isEmpty()) { T("No weekly reviews yet.", 14.sp, Dim, Modifier.padding(start = 4.dp)); return }
    var open by remember { mutableStateOf<Long?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEach { r ->
            val more = r.notes.any { it.isNotBlank() } || r.goals.isNotEmpty() || r.next.isNotEmpty()
            HCard(onClick = if (more) ({ open = if (open == r.time) null else r.time }) else null) {
                CardLabel(weekDay(r.day)) { if (r.avgMin > 0) Tx("${fmtDur(r.avgMin * 60_000L)} a day", 13.sp, H.Sub) }
                Spacer(Modifier.height(10.dp))
                StatRow(Weekly.aspects.mapIndexed { k, a -> (r.scores.getOrNull(k)?.takeIf { it > 0 }?.toString() ?: "-") to a }, valueSize = 26.sp)
                if (open == r.time) {
                    Weekly.aspects.forEachIndexed { k, a ->
                        r.notes.getOrNull(k)?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(14.dp))
                            Tx(a, 12.sp, H.Sub)
                            Spacer(Modifier.height(2.dp))
                            Tx(it, 15.sp, H.Ink, maxLines = 20)
                        }
                    }
                    if (r.goals.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        Tx("Goals", 12.sp, H.Sub)
                        r.goals.forEach { (g, d) -> TickRow(g, d) }
                    }
                    if (r.next.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Tx("Next week", 12.sp, H.Sub)
                        r.next.forEach { Tx(it, 15.sp, H.Ink, modifier = Modifier.padding(vertical = 6.dp), maxLines = 2) }
                    }
                }
            }
        }
    }
}

/** "2026-11-01" as "1 November". */
private fun weekDay(d: String): String = try {
    java.time.LocalDate.parse(d).let { "${it.dayOfMonth} ${it.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}" }
} catch (_: Exception) { d }
