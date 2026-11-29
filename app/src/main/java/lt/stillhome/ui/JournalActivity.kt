package lt.stillhome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.temporal.ChronoUnit

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import lt.stillhome.App
import lt.stillhome.core.Diary
import lt.stillhome.data.VideoRow
import java.time.LocalDate
import java.time.format.TextStyle as DateStyle
import java.util.Locale

/**
 * Video diary: tap the weekday on Home. Header sits exactly where Home's is, the rest rises in under it.
 * Week strip (a day with clips shows its first clip as a tiny picture behind the date), then a + to record
 * (today only), then that day's clips as a 3-wide grid. Past days: watch, edit the label, delete. Back = Home.
 */
class JournalActivity : BlackActivity() {
    private var today by mutableStateOf(LocalDate.parse(Diary.day()))
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        setContent { DiaryPage(today, resumes) }
    }

    // Back from recording / the player: reload. Left open past 04:00: the new day is "today".
    override fun onResume() {
        super.onResume(); today = LocalDate.parse(Diary.day())
        // Any clip left without a row (app killed before it saved) becomes a row, then the page reloads.
        val app = applicationContext
        Thread { Diary.adoptOrphans(app); runOnUiThread { resumes++ } }.start()
        resumes++
    }

    override fun finish() { super.finish(); @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out) }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, JournalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private val dao get() = App.db.dao()

// Day pages are numbered from a fixed start, so a page always means the same date.
private val EPOCH: LocalDate = LocalDate.of(2020, 1, 1)
private fun idx(d: LocalDate) = ChronoUnit.DAYS.between(EPOCH, d).toInt()
private fun dayAt(p: Int): LocalDate = EPOCH.plusDays(p.toLong())
private fun monday(d: LocalDate): LocalDate = d.minusDays((d.dayOfWeek.value - 1).toLong())
private fun mon(d: LocalDate) = d.month.getDisplayName(DateStyle.SHORT, Locale.ENGLISH)
private fun weekLabel(s: LocalDate): String {
    val e = s.plusDays(6)
    return if (s.month == e.month) "${s.dayOfMonth} to ${e.dayOfMonth} ${mon(e)}" else "${s.dayOfMonth} ${mon(s)} to ${e.dayOfMonth} ${mon(e)}"
}
private fun videos(n: Int) = if (n == 1) "1 video" else "$n videos"
private val FutureInk = Color(0xFF4D4D4D)

/**
 * Pinch on the page: fingers together = zoom out one level (day, then weeks, then months),
 * fingers apart = back in. Live squish while pinching; one level per pinch.
 * Two-finger moves are eaten here so the pager / scroll underneath don't also move.
 */
private fun Modifier.pinch(onLive: (Float) -> Unit, onStep: (Int) -> Unit, onEnd: () -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var zoom = 1f; var two = false; var fired = false
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.changes.none { it.pressed }) break
            if (e.changes.count { it.pressed } >= 2) two = true
            if (!two) continue
            e.changes.forEach { it.consume() }
            if (fired || e.changes.count { it.pressed } < 2) continue
            zoom *= e.calculateZoom()
            when {
                zoom < 0.72f -> { fired = true; onStep(1) }
                zoom > 1.4f -> { fired = true; onStep(-1) }
                else -> onLive(zoom)
            }
        }
        if (two) onEnd()
    }
}

/** 0 = one day (swipe through days), 1 = weeks, 2 = months. */
@Composable
private fun DiaryPage(today: LocalDate, rev: Int) {
    var focus by remember { mutableStateOf(today) }
    var lastToday by remember { mutableStateOf(today) }
    if (today != lastToday) { if (focus == lastToday) focus = today; lastToday = today }
    var level by remember { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    val squish = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    fun go(l: Int) {
        val n = l.coerceIn(0, 2)
        if (n != level) { level = n; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        scope.launch { squish.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 380f)) }
    }
    // Back steps out one zoom level before it leaves the diary.
    BackHandler(enabled = level > 0) { go(level - 1) }

    val rise = remember { Animatable(0f) }
    LaunchedEffect(Unit) { rise.animateTo(1f, tween(220, easing = LinearOutSlowInEasing)) }

    Box(Modifier.fillMaxSize().background(H.Bg).safeDrawingPadding()
        .pinch(onLive = { z -> scope.launch { squish.snapTo(1f + (z - 1f) * 0.6f) } },
            onStep = { go(level + it) },
            onEnd = { scope.launch { squish.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 380f)) } })
        .graphicsLayer { alpha = rise.value; translationY = (1 - rise.value) * 28.dp.toPx(); scaleX = squish.value; scaleY = squish.value }) {
        AnimatedContent(level, transitionSpec = {
            val out = targetState > initialState
            (fadeIn(tween(220, delayMillis = 70)) + scaleIn(tween(340, easing = FastOutSlowInEasing), initialScale = if (out) 1.18f else 0.82f)) togetherWith
                (fadeOut(tween(150)) + scaleOut(tween(340, easing = FastOutSlowInEasing), targetScale = if (out) 0.82f else 1.18f))
        }, label = "zoom") { l ->
            when (l) {
                0 -> DayLevel(today, focus, rev) { focus = it }
                1 -> WeeksLevel(today, focus, rev) { focus = it; go(0) }
                else -> MonthsLevel(today, focus, rev) { focus = it; go(0) }
            }
        }
    }
}

@Composable
private fun DayLevel(today: LocalDate, focus: LocalDate, rev: Int, onDay: (LocalDate) -> Unit) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = idx(focus.coerceAtMost(today))) { idx(today) + 1 }
    val day = dayAt(pager.currentPage)
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { onDay(dayAt(it)) } }
    LaunchedEffect(focus) { if (!pager.isScrollInProgress && idx(focus) != pager.currentPage && focus <= today) pager.scrollToPage(idx(focus)) }
    fun jump(d: LocalDate) { scope.launch { pager.animateScrollToPage(idx(d.coerceAtMost(today))) } }
    val isToday = day == today

    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Same spot and size as Home's header; slides the way you swiped.
            AnimatedContent(day, transitionSpec = {
                val fwd = targetState > initialState
                (slideInHorizontally(tween(260)) { if (fwd) it / 5 else -it / 5 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(260)) { if (fwd) -it / 5 else it / 5 } + fadeOut(tween(120)))
            }, label = "day") { d ->
                Column {
                    Tx(d.dayOfWeek.getDisplayName(DateStyle.FULL, Locale.ENGLISH), 30.sp, H.Ink, FontWeight.SemiBold)
                    Tx("${d.dayOfMonth} ${d.month.getDisplayName(DateStyle.FULL, Locale.ENGLISH)}" + if (d == today) "" else " · past day", 14.sp, H.Sub)
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Tx(weekLabel(monday(day)), 13.sp, H.Sub, modifier = Modifier.weight(1f))
                AnimatedVisibility(!isToday, enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 0.8f)) {
                    Tx("Today", 13.sp, H.Ink, FontWeight.Medium, Modifier.heightIn(min = 44.dp).clip(CircleShape)
                        .border(1.dp, H.Line, CircleShape).semantics { role = Role.Button }
                        .clickable { jump(today) }.padding(horizontal = 16.dp, vertical = 13.dp))
                }
            }
            WeekStrip(monday(day), day, today, rev, onWeek = { jump(day.plusDays(it.toLong())) }) { jump(it) }
        }
        // Swipe left / right = the next / previous day; the page follows the finger.
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { p -> DayClips(dayAt(p), today, rev) }
    }
    // Floating + (white, like the rest of the app), only on today. Pops in / out.
    AnimatedVisibility(isToday, Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 64.dp),
        enter = fadeIn() + scaleIn(initialScale = 0.6f), exit = fadeOut() + scaleOut(targetScale = 0.6f)) {
        Fab(H.Ink, H.Bg, "Record a video") { RecordActivity.open(ctx) }
    }
    }
}

@Composable
private fun DayClips(d: LocalDate, today: LocalDate, rev: Int) {
    val ctx = LocalContext.current
    val key = d.toString()
    val clips = remember(key, rev) { dao.videosFor(key) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (clips.isEmpty()) Tx(if (d == today) "Tap + to record your day." else "Nothing recorded this day.", 15.sp, H.Sub,
            modifier = Modifier.fillMaxWidth().padding(top = if (d == today) 0.dp else 12.dp), maxLines = 2)
        else Grid(clips) { VideoActivity.open(ctx, key, it.id) }
        Spacer(Modifier.height(100.dp))   // room under the floating +
    }
}

/** Full width, soft corners, a bit slimmer. Sinks a little under the finger. */
@Composable
private fun PlusButton(onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val down by press.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) 0.96f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "plus")
    Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp).height(50.dp).graphicsLayer { scaleX = s; scaleY = s }
        .clip(RoundedCornerShape(18.dp)).background(H.Ink)
        .semantics { contentDescription = "Record a video"; role = Role.Button }
        .clickable(interactionSource = press, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center) { Tx("+", 28.sp, H.Bg, FontWeight.Light) }
}

/** Mon..Sun. The outline slides to the picked day; swipe the strip = a week back / forward. */
@Composable
private fun WeekStrip(start: LocalDate, sel: LocalDate, today: LocalDate, rev: Int, onWeek: (Int) -> Unit, onPick: (LocalDate) -> Unit) {
    val covers = remember(start, rev) {
        dao.videosBetween(start.toString(), start.plusDays(6).toString()).groupBy { it.day }.mapValues { it.value.first().thumb }
    }
    val week by rememberUpdatedState(onWeek)
    BoxWithConstraints(Modifier.fillMaxWidth().pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
            if (total > 140) week(-7) else if (total < -140) week(7)
        }) { _, dx -> total += dx }
    }) {
        val gap = 2.dp
        val cell = (maxWidth - gap * 6) / 7
        val i = ChronoUnit.DAYS.between(start, sel).toInt().coerceIn(0, 6)
        val x by animateDpAsState((cell + gap) * i, spring(dampingRatio = 0.7f, stiffness = 500f), label = "sel")
        AnimatedContent(start, transitionSpec = {
            val fwd = targetState > initialState
            (slideInHorizontally(tween(280)) { if (fwd) it / 3 else -it / 3 } + fadeIn(tween(200))) togetherWith
                (slideOutHorizontally(tween(280)) { if (fwd) -it / 3 else it / 3 } + fadeOut(tween(140)))
        }, label = "week") { s ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                (0L..6L).forEach { k ->
                    val d = s.plusDays(k)
                    DayCell(d, false, today, covers[d.toString()], Modifier.width(cell), 64.dp, true, onPick)
                }
            }
        }
        Box(Modifier.offset(x = x).size(cell, 64.dp).border(1.5.dp, H.Ink, RoundedCornerShape(14.dp)))
    }
}

/** One date: tiny cover picture if it has clips, dim and dead if it's in the future. */
@Composable
private fun DayCell(d: LocalDate, outlined: Boolean, today: LocalDate, cover: String?, modifier: Modifier, height: Dp,
                    letter: Boolean, onPick: (LocalDate) -> Unit) {
    val future = d > today
    val shape = RoundedCornerShape(if (height < 56.dp) 12.dp else 14.dp)
    Box(modifier.height(height).clip(shape).background(H.Bg)
        .then(if (outlined) Modifier.border(1.5.dp, H.Ink, shape) else Modifier)
        .semantics {
            contentDescription = d.dayOfWeek.getDisplayName(DateStyle.FULL, Locale.ENGLISH) + " ${d.dayOfMonth} ${mon(d)}" + if (cover != null) ", has videos" else ""
            role = Role.Tab; selected = outlined
        }
        .then(if (future) Modifier else Modifier.clickable { onPick(d) }),
        contentAlignment = Alignment.Center) {
        if (cover != null) {
            Thumb(cover, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Color(0x73000000)))
        }
        val ink = when { cover != null -> Color.White; future -> FutureInk; else -> H.Ink }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (letter) Tx(d.dayOfWeek.getDisplayName(DateStyle.NARROW, Locale.ENGLISH), 12.sp,
                if (cover != null) Color(0xCCFFFFFF) else if (future) FutureInk else H.Sub)
            Tx("${d.dayOfMonth}", if (letter) 16.sp else 14.sp, ink, if (d == today) FontWeight.Bold else FontWeight.Medium)
        }
    }
}

/** Every clip, once: first cover per day + count per day, and how far back the zoomed views go. */
private class Overview(val covers: Map<String, String>, val counts: Map<String, Int>, val first: LocalDate)

@Composable
private fun rememberOverview(today: LocalDate, focus: LocalDate, rev: Int) = remember(today, rev) {
    val all = dao.videosBetween(EPOCH.toString(), today.toString())
    val byDay = all.groupBy { it.day }
    val oldest = all.minOfOrNull { it.day }?.let { LocalDate.parse(it) } ?: today
    Overview(byDay.mapValues { it.value.first().thumb }, byDay.mapValues { it.value.size },
        minOf(oldest, focus, today.minusMonths(11).withDayOfMonth(1)))
}

@Composable
private fun LevelHeader(title: String, hint: String) = Column(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 8.dp)) {
    Tx(title, 30.sp, H.Ink, FontWeight.SemiBold)
    Tx(hint, 14.sp, H.Sub)
}

/** Weeks, newest on top. Tap a day = open it. */
@Composable
private fun WeeksLevel(today: LocalDate, focus: LocalDate, rev: Int, onDay: (LocalDate) -> Unit) {
    val o = rememberOverview(today, focus, rev)
    val weeks = remember(o, today) { generateSequence(monday(today)) { it.minusWeeks(1) }.takeWhile { it >= monday(o.first) }.toList() }
    val list = rememberLazyListState((weeks.indexOf(monday(focus)) - 1).coerceAtLeast(0))
    Column(Modifier.fillMaxSize()) {
        LevelHeader("Weeks", "pinch for months · spread for days")
        LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(weeks, key = { it.toEpochDay() }) { w ->
                Column(Modifier.animateItem(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val n = (0L..6L).sumOf { o.counts[w.plusDays(it).toString()] ?: 0 }
                    Tx(weekLabel(w) + if (n > 0) " · " + videos(n) else "", 13.sp, if (n > 0) H.Ink else H.Sub)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        (0L..6L).forEach { k ->
                            val d = w.plusDays(k)
                            DayCell(d, d == focus, today, o.covers[d.toString()], Modifier.weight(1f), 56.dp, true, onDay)
                        }
                    }
                }
            }
        }
    }
}

/** Months as small calendars, newest on top. Tap a day = open it. */
@Composable
private fun MonthsLevel(today: LocalDate, focus: LocalDate, rev: Int, onDay: (LocalDate) -> Unit) {
    val o = rememberOverview(today, focus, rev)
    val months = remember(o, today) {
        generateSequence(today.withDayOfMonth(1)) { it.minusMonths(1) }.takeWhile { it >= o.first.withDayOfMonth(1) }.toList()
    }
    val list = rememberLazyListState(months.indexOf(focus.withDayOfMonth(1)).coerceAtLeast(0))
    Column(Modifier.fillMaxSize()) {
        LevelHeader("Months", "spread fingers for weeks")
        LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp)) {
            items(months, key = { it.toEpochDay() }) { m ->
                val end = m.plusMonths(1).minusDays(1)
                val n = (1..end.dayOfMonth).sumOf { o.counts[m.withDayOfMonth(it).toString()] ?: 0 }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Tx(m.month.getDisplayName(DateStyle.FULL, Locale.ENGLISH) + if (m.year != today.year) " ${m.year}" else "",
                            18.sp, H.Ink, FontWeight.SemiBold, Modifier.weight(1f))
                        if (n > 0) Tx(videos(n), 13.sp, H.Sub)
                    }
                    Row { listOf("M", "T", "W", "T", "F", "S", "S").forEach { Tx(it, 11.sp, H.Sub, modifier = Modifier.weight(1f).padding(start = 2.dp)) } }
                    var w = monday(m)
                    while (w <= end) {
                        val ws = w
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            (0L..6L).forEach { k ->
                                val d = ws.plusDays(k)
                                if (d.month != m.month) Spacer(Modifier.weight(1f).height(44.dp))
                                else DayCell(d, d == focus, today, o.covers[d.toString()], Modifier.weight(1f), 44.dp, false, onDay)
                            }
                        }
                        w = w.plusWeeks(1)
                    }
                }
            }
        }
    }
}

/** TikTok-profile grid: 3 tall thumbnails per row, length on the picture, caption under it. Tiles rise in one after another. */
@Composable
private fun Grid(clips: List<VideoRow>, onOpen: (VideoRow) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    clips.chunked(3).forEachIndexed { r, row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEachIndexed { c, v ->
                val a = remember(v.id) { Animatable(0f) }
                LaunchedEffect(v.id) { delay((r * 3 + c) * 40L); a.animateTo(1f, tween(280, easing = LinearOutSlowInEasing)) }
                Column(Modifier.weight(1f).graphicsLayer { alpha = a.value; translationY = (1 - a.value) * 18.dp.toPx() }
                    .semantics { contentDescription = "Video, " + Diary.fmtLen(v.durMs) + if (v.caption.isNotEmpty()) ", ${v.caption}" else "" }
                    .clickable { onOpen(v) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(10.dp)).background(H.Card)) {
                        Thumb(v.thumb, Modifier.fillMaxSize())
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp)
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
                        Tx(Diary.fmtLen(v.durMs), 12.sp, Color.White, FontWeight.Medium, Modifier.align(Alignment.BottomStart).padding(6.dp))
                        if (v.mood > 0) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { MoodDots(v.mood, null) }
                    }
                    Tx(v.caption.ifEmpty { " " }, 13.sp, H.Sub, maxLines = 1)
                }
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
