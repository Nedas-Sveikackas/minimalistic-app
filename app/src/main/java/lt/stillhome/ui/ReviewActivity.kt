package lt.stillhome.ui

import android.app.usage.UsageStatsManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import lt.stillhome.App
import lt.stillhome.core.Apps
import lt.stillhome.core.Cats
import lt.stillhome.core.Clock
import lt.stillhome.core.Limits
import lt.stillhome.core.WeekReview
import lt.stillhome.core.Weekly
import lt.stillhome.core.fmtDur
import lt.stillhome.data.Store
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Weekly review (section 14: overview, last week's goals, 1-10 ratings, next week's goals, Skip 1 hour) and the end-of-baseline summary (section 13).
 * Back is disabled; the Done button is at the very end, so it can only be dismissed after scrolling through.
 */
class ReviewActivity : BlackActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val baseline = intent.getBooleanExtra("baseline", false)
        setContent { if (baseline) BaselineSummary() else WeekReviewPage() }
    }

    @androidx.compose.runtime.Composable
    private fun BaselineSummary() {
        BackHandler { }
        val avgScreen = Store.int("baselineAvgScreen", 0)
        val guess = Store.str("quiz.guessH", "?")
        Page {
            Title("Baseline week done")
            T("You guessed ${hoursText(guess)}/day. Real: ${fmtDur(avgScreen * 60_000L)}/day.", 18.sp, White)
            Section("Budgets set (70% of your baseline)")
            Cats.budgeted.forEach { T("$it: ${Limits.budget(it)} min/day", 16.sp) }
            Section("Now active")
            T("Budgets, cooldowns and blocked hours are on. Lockdown is armed: accessibility, notification access, usage access, " +
                "this app's App info and its battery/autostart pages now send you home.", 15.sp, Dim)
            Spacer(Modifier.height(24.dp))
            Btn("Done") { Store.set("baselineSummary", null); goHome() }
        }
    }

    @androidx.compose.runtime.Composable
    private fun WeekReviewPage() {
        BackHandler { }
        val from = Clock.startOfDay(Clock.date().minusDays(6))
        val today = Clock.day()
        val screen = remember { App.db.dao().screenSince(Clock.daysAgo(7)).filter { it.day < today } }
        val perApp = remember { usagePerApp(from) }
        val saved = remember { Weekly.draft() }
        fun strs(k: String) = saved?.optJSONArray(k)?.let { a -> List(a.length()) { a.optString(it) } }
        val last = remember { Weekly.goals() }
        val done = remember {
            val d = strs("d")?.toSet() ?: if (Weekly.duringWeek()) Weekly.done() else emptySet()
            mutableStateMapOf(*last.map { it to (it in d) }.toTypedArray())
        }
        val scores = remember { mutableStateListOf(*Array(3) { i -> saved?.optJSONArray("s")?.optInt(i) ?: 0 }) }
        val notes = remember { mutableStateListOf(*Array(3) { i -> strs("n")?.getOrNull(i) ?: "" }) }
        val next = remember { mutableStateListOf(*(strs("x") ?: emptyList()).toTypedArray()) }
        var draft by remember { mutableStateOf(saved?.optString("t") ?: "") }
        fun keep(durable: Boolean = false) = Weekly.saveDraft(scores.toList(), notes.toList(), next.toList(), done.filterValues { it }.keys.toList(), draft, durable)
        var sasDue by remember { mutableStateOf(selfCheckDue()) }
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { sasDue = selfCheckDue() } }
        val avg = if (screen.isEmpty()) 0L else screen.sumOf { it.seconds } / 60 / screen.size
        val goalMin = Store.int("targetMin", 120).toLong()

        Box(Modifier.fillMaxSize().background(H.Bg).safeDrawingPadding().imePadding()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tx("Week review", 30.sp, H.Ink, FontWeight.SemiBold, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallBtn("Skip 1h") { keep(durable = true); Weekly.skip(); goHome() }
                    SmallBtn("Change time") { keep(durable = true); Weekly.skip()
                        startActivity(Intent(this@ReviewActivity, SettingsActivity::class.java).putExtra("page", "weekly")); finish() }
                }

                // Phone time: the average as the hero, the 7 days as bars, the top 3 apps.
                HCard {
                    CardLabel("Last 7 days")
                    Spacer(Modifier.height(8.dp))
                    Hero(fmtDur(avg * 60_000), "a day, goal ${fmtDur(goalMin * 60_000)}", warn = avg > goalMin)
                    if (screen.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        val scale = maxOf(screen.maxOf { it.seconds }, goalMin * 60).coerceAtLeast(1)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            screen.forEach { s -> DayBar(LocalDate.parse(s.day).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                s.seconds, scale, s.seconds > goalMin * 60) }
                        }
                    }
                    if (perApp.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        StatRow(perApp.take(3).map { (pkg, ms) -> fmtDur(ms) to Apps.label(this@ReviewActivity, pkg) })
                    }
                }

                if (sasDue) HCard {
                    CardLabel("Self-check due")
                    Spacer(Modifier.height(8.dp))
                    SmallBtn("Start") { startActivity(Intent(this@ReviewActivity, OnboardingActivity::class.java).putExtra("page", "sas")) }
                }

                if (last.isNotEmpty()) HCard {
                    CardLabel("Last week's goals")
                    Spacer(Modifier.height(8.dp))
                    Hero("${done.count { it.value }} of ${last.size}")
                    Spacer(Modifier.height(6.dp))
                    last.forEach { g -> TickRow(g, done[g] == true) { done[g] = done[g] != true; keep() } }
                }

                Weekly.aspects.forEachIndexed { i, a ->
                    HCard {
                        CardLabel(a) { if (i == 0) Tx("1 worst, 10 best", 12.sp, H.Sub) }
                        Spacer(Modifier.height(10.dp))
                        ScoreChips(scores[i]) { scores[i] = it; keep() }
                        Spacer(Modifier.height(10.dp))
                        Field(notes[i], { notes[i] = it; keep() }, "What went well, what didn't", size = 15.sp, modifier = Modifier.heightIn(min = 72.dp))
                    }
                }

                HCard {
                    CardLabel("Next week's goals")
                    Spacer(Modifier.height(4.dp))
                    next.forEachIndexed { i, g ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Tx(g, 15.sp, H.Ink, modifier = Modifier.weight(1f), maxLines = 2)
                            RemoveX { next.removeAt(i); keep() }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    GoalAddRow(draft, { draft = it; keep() }) { draft.trim().takeIf { it.isNotEmpty() && it !in next }?.let { next.add(it) }; draft = ""; keep() }
                }

                Spacer(Modifier.height(8.dp))
                val why = when {
                    sasDue -> "Do the self-check first"
                    0 in scores && next.isEmpty() -> "Rate all 3 and add a goal"
                    0 in scores -> "Rate all 3"
                    next.isEmpty() -> "Add a goal"
                    else -> null
                }
                why?.let { Tx(it, 13.sp, H.Sub, modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)) }
                WideBtn("Done", enabled = why == null) {
                    Weekly.save(WeekReview(Clock.now(), Store.str("review.pending", Clock.day()), scores.toList(), notes.map { it.trim() },
                        last.map { it to (done[it] == true) }, next.toList(), avg.toInt()))
                    goHome()
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    /** One day of the week: short name, a thick rounded bar (red when over the goal), the time. */
    @androidx.compose.runtime.Composable
    private fun DayBar(day: String, sec: Long, scale: Long, over: Boolean) =
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tx(day, 13.sp, H.Sub, modifier = Modifier.width(40.dp))
            Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(H.Track)) {
                Box(Modifier.fillMaxWidth((sec.toFloat() / scale).coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape)
                    .background(if (over) H.Warn else H.Ink))
            }
            Tx(fmtDur(sec * 1000), 13.sp, H.Ink, FontWeight.Medium,
                Modifier.width(70.dp).padding(start = 10.dp))
        }

    private fun selfCheckDue(): Boolean {
        val last = App.db.dao().events("sas", 1).firstOrNull()?.time ?: Store.long("setupAt", Clock.now())
        return Clock.now() - last > 28 * 86400_000L
    }

    /** Same engine as the home card, summed over the review's days. */
    private fun usagePerApp(from: Long): List<Pair<String, Long>> = try {
        val sum = HashMap<String, Long>()
        var d = Clock.date(from)
        while (d <= Clock.date()) {
            lt.stillhome.core.ScreenTime.day(this, d)?.apps?.forEach { sum.merge(it.pkg, it.ms, Long::plus) }
            d = d.plusDays(1)
        }
        sum.filter { it.value > 60_000 && it.key != packageName }.toList().sortedByDescending { it.second }
    } catch (_: Exception) { emptyList() }

    private fun goHome() { startActivity(Intent(this, MainActivity::class.java)); finish() }
}

/** Free-text goal field + round add button (the weekly review and Settings > Weekly review). */
@androidx.compose.runtime.Composable
internal fun GoalAddRow(text: String, onText: (String) -> Unit, onAdd: () -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(text, { onText(it.replace('\n', ' ')) }, "New goal", singleLine = true, modifier = Modifier.weight(1f), size = 16.sp)
        PlusBtn(enabled = text.isNotBlank(), onClick = onAdd)
    }
