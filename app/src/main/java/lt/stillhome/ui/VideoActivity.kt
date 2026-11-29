package lt.stillhome.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import lt.stillhome.App
import lt.stillhome.core.Clock
import lt.stillhome.core.Diary
import lt.stillhome.data.VideoRow

/**
 * Plays a day's clips full screen, TikTok style: loops, tap = pause, swipe up / down = next / previous clip of that day.
 * Caption + mood + time at the bottom. Edit (caption, mood) and Delete work on every day, past ones included.
 */
class VideoActivity : BlackActivity() {
    /** Per-player state the VideoView callbacks read (they outlive a recomposition). */
    private class Hold { var id = -1L; var playing = true; var pos = 0 }
    private val hold = Hold()
    private var view: VideoView? = null

    // Screen off / app switch: remember where we were, so coming back doesn't restart from 0:00.
    override fun onPause() { super.onPause(); view?.let { if (it.currentPosition > 0) hold.pos = it.currentPosition } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val day = intent.getStringExtra("day") ?: return finish()
        val id = intent.getLongExtra("id", 0)
        setContent { Player(day, id) }
    }

    @Composable
    private fun Player(day: String, startId: Long) {
        val dao = App.db.dao()
        var clips by remember { mutableStateOf(dao.videosFor(day)) }
        var index by remember { mutableIntStateOf(clips.indexOfFirst { it.id == startId }.coerceAtLeast(0)) }
        var editing by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        val v = clips.getOrNull(index) ?: run { finish(); return }

        if (editing) {
            BackHandler { editing = false }
            Box(Modifier.fillMaxSize().background(H.Bg).safeDrawingPadding()) {
                LabelEditor(title = "Edit", thumb = v.thumb, length = v.durMs, caption = v.caption, mood = v.mood,
                    saveText = "Save", onSave = { c, m ->
                        dao.updateVideo(v.copy(caption = Diary.cleanCaption(c), mood = m)); clips = dao.videosFor(day); editing = false
                    }, secondText = "Cancel", onSecond = { editing = false })
            }
            return
        }

        var playing by remember(v.id) { mutableStateOf(true) }
        val slide = remember { androidx.compose.animation.core.Animatable(0f) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var pos by remember(v.id) { mutableIntStateOf(0) }
        var len by remember(v.id) { mutableIntStateOf(0) }
        LaunchedEffect(v.id) { while (true) { view?.let { if (it.duration > 0) { len = it.duration; pos = it.currentPosition } }; kotlinx.coroutines.delay(100) } }
        Box(Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(clips.size, index) {
                val h = size.height.toFloat()
                detectVerticalDragGestures(onDragEnd = {
                    val dy = slide.value
                    val next = dy < -120 && index < clips.size - 1; val prev = dy > 120 && index > 0
                    scope.launch {
                        if (next || prev) {
                            slide.animateTo(if (next) -h else h, androidx.compose.animation.core.tween(180))
                            if (next) index++ else index--; confirm = false
                            slide.snapTo(if (next) h else -h)
                        }
                        slide.animateTo(0f, androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                    }
                }) { _, d ->
                    // At the ends it only gives a little (rubber band).
                    val edge = (slide.value + d < 0 && index == clips.size - 1) || (slide.value + d > 0 && index == 0)
                    scope.launch { slide.snapTo(slide.value + if (edge) d * 0.3f else d) }
                }
            }
            .graphicsLayer { translationY = slide.value }
            .clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) { playing = !playing }) {
            if (Diary.file(this@VideoActivity, v.file).exists()) Clip(v, playing)
            else Tx("Video file missing", 15.sp, Color(0xCCFFFFFF), modifier = Modifier.align(Alignment.Center))
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Box(Modifier.align(Alignment.TopStart).padding(12.dp).size(48.dp).clip(CircleShape).background(Color(0x66000000))
                    .semantics { contentDescription = "Close"; role = Role.Button }
                    .clickable { finish() }, contentAlignment = Alignment.Center) { Tx("✕", 18.sp, Color.White) }
                if (clips.size > 1) Tx("${index + 1} / ${clips.size}", 13.sp, Color(0xCCFFFFFF),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp))
                if (!playing) Tx("▶", 54.sp, Color(0xCCFFFFFF), modifier = Modifier.align(Alignment.Center))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Tx(time(v.time) + " · " + Diary.fmtLen(v.durMs), 13.sp, Color(0xCCFFFFFF), modifier = Modifier.weight(1f))
                        if (v.mood > 0) MoodDots(v.mood, null)
                    }
                    if (v.caption.isNotEmpty()) Tx(v.caption, 16.sp, Color.White, maxLines = 6)
                    if (confirm) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Tx("Delete this video?", 15.sp, Color.White, modifier = Modifier.weight(1f))
                        Pill("Delete", Color(0xFFC9373C), Color.White) {
                            dao.deleteVideo(v.id); Diary.deleteFiles(this@VideoActivity, v.file, v.thumb)
                            clips = dao.videosFor(day); index = index.coerceAtMost(clips.size - 1); confirm = false
                            if (clips.isEmpty()) finish()
                        }
                        Pill("Keep", Color(0x33FFFFFF), Color.White) { confirm = false }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Edit", Color(0x33FFFFFF), Color.White) { editing = true }
                        Pill("Delete", Color(0x33FFFFFF), Color.White) { confirm = true }
                    }
                    if (len > 0) Seek(pos.toFloat() / len) { f -> view?.let { it.seekTo((f * len).toInt()); pos = (f * len).toInt(); hold.pos = pos } }
                }
            }
        }
    }

    @Composable
    private fun Clip(v: VideoRow, playing: Boolean) {
        // VideoView sized to fit inside the screen, original format kept (sideways clips get black bars, nothing cut off).
        AndroidView(factory = { ctx ->
            val frame = android.widget.FrameLayout(ctx)
            val vv = VideoView(ctx)
            vv.setOnPreparedListener { mp ->
                mp.isLooping = true
                val vw = mp.videoWidth; val vh = mp.videoHeight; val w = frame.width; val h = frame.height
                if (vw > 0 && vh > 0 && w > 0 && h > 0) {
                    val k = minOf(w.toFloat() / vw, h.toFloat() / vh)
                    vv.layoutParams = android.widget.FrameLayout.LayoutParams((vw * k).toInt(), (vh * k).toInt(), android.view.Gravity.CENTER)
                }
                if (hold.pos > 0) vv.seekTo(hold.pos)
                if (hold.playing) vv.start() else vv.seekTo(maxOf(hold.pos, 1))
            }
            frame.addView(vv, android.widget.FrameLayout.LayoutParams(-1, -1, android.view.Gravity.CENTER))
            view = vv
            frame
        }, update = { frame ->
            val vv = frame.getChildAt(0) as VideoView
            hold.playing = playing
            if (hold.id != v.id) { hold.id = v.id; hold.pos = 0; vv.setVideoURI(Uri.fromFile(Diary.file(vv.context, v.file))) }
            else if (playing && !vv.isPlaying) vv.start()
            else if (!playing && vv.isPlaying) { vv.pause(); hold.pos = vv.currentPosition }
        }, modifier = Modifier.fillMaxSize())
    }

    @Composable
    private fun Seek(frac: Float, onSeek: (Float) -> Unit) {
        var held by remember { mutableStateOf(false) }
        var w by remember { mutableIntStateOf(1) }
        // 44dp touch strip, thin line in the middle.
        Box(Modifier.fillMaxWidth().height(44.dp).onSizeChanged { w = it.width.coerceAtLeast(1) }
            .semantics { contentDescription = "Video position" }
            .pointerInput(Unit) { detectTapGestures { onSeek((it.x / w).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { held = true; onSeek((it.x / w).coerceIn(0f, 1f)) },
                    onDragEnd = { held = false }, onDragCancel = { held = false }) { c, _ -> onSeek((c.position.x / w).coerceIn(0f, 1f)) }
            }, contentAlignment = Alignment.CenterStart) {
            val t = if (held) 4.dp else 2.dp
            Box(Modifier.fillMaxWidth().height(t).clip(CircleShape).background(Color(0x33FFFFFF)))
            Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(t).clip(CircleShape).background(Color.White))
        }
    }

    private fun time(t: Long) = Clock.dateTime(t).let { "%02d:%02d".format(it.hour, it.minute) }

    companion object {
        fun open(ctx: Context, day: String, id: Long) = ctx.startActivity(Intent(ctx, VideoActivity::class.java)
            .putExtra("day", day).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun Pill(text: String, bg: Color, fg: Color, onClick: () -> Unit) =
    Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(bg).clickable(onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Tx(text, 14.sp, fg, FontWeight.Medium) }
