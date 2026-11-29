package lt.stillhome.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.width
import androidx.lifecycle.lifecycleScope
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lt.stillhome.App
import lt.stillhome.core.Clock
import lt.stillhome.core.Diary
import lt.stillhome.data.VideoRow

/**
 * + on the diary page. Full black camera, front first, flip, tap to start / stop, no time limit.
 * The clip is saved (a row with no caption) the moment recording stops, so home / a kill never loses it.
 * The label step only edits caption + mood; Discard asks once, then deletes row + files.
 */
class RecordActivity : BlackActivity() {
    private enum class Step { System, Camera, Label }   // System = the phone's own camera app is open

    private var step by mutableStateOf(Step.Camera)
    private var front by mutableStateOf(true)
    private var recording: Recording? = null
    private var recStart by mutableLongStateOf(0L)      // 0 = not recording
    private var error by mutableStateOf<String?>(null)

    private var name = ""
    private var day = ""
    private var clip by mutableStateOf<Pair<String, Long>?>(null)   // thumb, length
    private var rowId = 0L
    private var camOk by mutableStateOf(false)
    private var micOk by mutableStateOf(false)
    private var askedOnce = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var previewView: PreviewView? = null
    private var camera: Camera? = null
    // Camera extras: zoom (pinch or the chips), tap to focus, light, 3 s timer.
    private var zoom by mutableStateOf(1f)
    private var zoomMin by mutableStateOf(1f)
    private var zoomMax by mutableStateOf(1f)
    private var light by mutableStateOf(false)
    private var timer by mutableStateOf(false)
    private var countdown by mutableStateOf(0)
    private var focusAt by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)
    private var focusTick by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Recreated while the phone's camera was open: the result still comes back here.
            name = savedInstanceState.getString("name") ?: ""; day = savedInstanceState.getString("day") ?: ""
            if (savedInstanceState.getBoolean("sys")) step = Step.System
        } else if (has(Manifest.permission.CAMERA)) openSystem()
        setContent { RecordScreen() }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("name", name); out.putString("day", day); out.putBoolean("sys", step == Step.System)
    }

    // The phone's own camera app (all its zoom, modes, stabilisation). It writes into the diary folder.
    private val sysCam = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fromSystem(r.resultCode == RESULT_OK, r.data?.data)
    }

    /** Opens the phone's camera. false = no camera app, use the built-in one. */
    private fun openSystem(): Boolean {
        val now = Clock.now(); name = Diary.newName(now); day = Diary.day(now)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", Diary.file(this, "$name.mp4"))
        val i = Intent(MediaStore.ACTION_VIDEO_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri("", uri)
        return runCatching { sysCam.launch(i); step = Step.System; true }.getOrElse { step = Step.Camera; false }
    }

    /** Back from the phone's camera: the clip is in our folder, or (some camera apps) only at [data]. Cancel = back to the diary. */
    private fun fromSystem(ok: Boolean, data: Uri?) {
        val f = Diary.file(this, "$name.mp4")
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                if (ok && f.length() == 0L && data != null)
                    runCatching { contentResolver.openInputStream(data)?.use { inp -> f.outputStream().use { inp.copyTo(it) } } }
            }
            if (f.exists() && f.length() > 0L) finishClip() else { f.delete(); finish() }
        }
    }

    // Leaving mid-recording (home, screen off) stops it and goes to the label step.
    override fun onPause() { super.onPause(); stop() }

    // Granted in Settings and came back: pick it up.
    override fun onResume() {
        super.onResume()
        camOk = has(Manifest.permission.CAMERA); micOk = has(Manifest.permission.RECORD_AUDIO)
        if (camOk && error == "Camera permission is off") error = null
    }

    private fun openSettings() = startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.fromParts("package", packageName, null)))

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun bind() {
        val view = previewView ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            runCatching {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .build()
                // Saved file matches the mirrored front preview.
                val vc = VideoCapture.Builder(recorder).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
                provider.unbindAll()
                val cam = provider.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview, vc)
                camera = cam; videoCapture = vc; error = null
                cam.cameraInfo.zoomState.removeObservers(this)
                cam.cameraInfo.zoomState.observe(this) { z -> zoom = z.zoomRatio; zoomMin = z.minZoomRatio; zoomMax = z.maxZoomRatio }
                applyLight()
            }.onFailure { error = "Camera didn't start" }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("MissingPermission")
    private fun start() {
        val vc = videoCapture ?: return
        if (recording != null) return
        if (!Diary.spaceOk(this)) { error = "Phone storage is almost full"; return }
        val now = Clock.now()
        name = Diary.newName(now); day = Diary.day(now)
        val out = FileOutputOptions.Builder(Diary.file(this, "$name.mp4")).build()
        recording = vc.output.prepareRecording(this, out)
            .apply { if (micOk) withAudioEnabled() }
            .start(ContextCompat.getMainExecutor(this)) { ev ->
                when (ev) {
                    is VideoRecordEvent.Start -> recStart = Clock.now()
                    is VideoRecordEvent.Finalize -> {
                        recording = null; recStart = 0
                        val f = Diary.file(this, "$name.mp4")
                        if (ev.hasError() && (!f.exists() || f.length() == 0L)) { f.delete(); error = "Too short, try again" }
                        else finishClip()
                    }
                }
            }
    }

    private fun stop() { recording?.stop() }

    private fun zoomTo(r: Float) { camera?.cameraControl?.setZoomRatio(r.coerceIn(zoomMin, zoomMax)) }

    /** Back camera: the torch. Front camera: screen at full brightness + a white frame (a ring light). */
    private fun applyLight() {
        camera?.let { if (it.cameraInfo.hasFlashUnit()) it.cameraControl.enableTorch(light && !front) }
        window.attributes = window.attributes.apply {
            screenBrightness = if (light && front) 1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun tapFocus(v: PreviewView, x: Float, y: Float) {
        val cam = camera ?: return
        val pt = v.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS).build())
        focusAt = androidx.compose.ui.geometry.Offset(x, y); focusTick++
    }

    /** Record button: straight away, or after a 3 2 1 if the timer is on. */
    private fun press() {
        if (recStart > 0) { stop(); return }
        if (countdown > 0) { countdown = 0; return }        // tap during the count = cancel
        if (!timer) { start(); return }
        lifecycleScope.launch {
            countdown = 3
            while (countdown > 0) { delay(1000); if (countdown == 0) return@launch; countdown-- }
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun gestures(v: PreviewView) {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(zoom * d.scaleFactor); return true }
        })
        var multi = false
        v.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> multi = false
                MotionEvent.ACTION_POINTER_DOWN -> multi = true
                MotionEvent.ACTION_UP -> if (!multi && e.eventTime - e.downTime < 250) tapFocus(v, e.x, e.y)
            }
            true
        }
    }

    // Thumbnail off the main thread, then the row goes in right away (even if the activity is already gone).
    private fun finishClip() {
        val n = name; val d = day; val t = Diary.timeOf("$n.mp4") ?: Clock.now()
        val app = applicationContext
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            val r = Diary.finish(app, n)
            val id = if (r == null) { Diary.file(app, "$n.mp4").delete(); 0L }
                else App.db.dao().insertVideo(VideoRow(day = d, time = t, file = "$n.mp4", thumb = r.first, durMs = r.second))
            withContext(Dispatchers.Main) {
                if (isDestroyed) return@withContext
                if (r == null) { error = "Couldn't save that one"; return@withContext }
                rowId = id; clip = r; step = Step.Label
            }
        }
    }

    private fun save(caption: String, mood: Int) {
        val dao = App.db.dao()
        dao.video(rowId)?.let { dao.updateVideo(it.copy(caption = Diary.cleanCaption(caption), mood = mood)) }
        clip = null; finish()
    }

    private fun discard() {
        clip?.let { Diary.deleteFiles(this, "$name.mp4", it.first) }
        if (rowId != 0L) App.db.dao().deleteVideo(rowId)
        rowId = 0; clip = null
        if (!has(Manifest.permission.CAMERA) || !openSystem()) step = Step.Camera
    }

    @Composable
    private fun RecordScreen() {
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            camOk = has(Manifest.permission.CAMERA); micOk = has(Manifest.permission.RECORD_AUDIO)
            if (!camOk) error = "Camera permission is off"
        }
        LaunchedEffect(Unit) {
            camOk = has(Manifest.permission.CAMERA); micOk = has(Manifest.permission.RECORD_AUDIO)
            val need = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).filterNot { has(it) }
            if (need.isNotEmpty() && !askedOnce) { askedOnce = true; ask.launch(need.toTypedArray()) }
        }
        when (step) {
            Step.System -> Box(Modifier.fillMaxSize().background(Color.Black))
            Step.Camera -> CameraStep()
            Step.Label -> {
                val c = clip
                var sure by androidx.compose.runtime.remember { mutableStateOf(false) }
                Box(Modifier.fillMaxSize().background(H.Bg).safeDrawingPadding()) {
                    LabelEditor(title = "New video", thumb = c?.first, length = c?.second ?: 0, caption = "", mood = 0,
                        saveText = "Save", onSave = ::save, onBack = ::save, secondText = if (sure) "Yes, delete" else "Discard",
                        onSecond = { if (sure) discard() else sure = true })
                }
            }
        }
    }

    @Composable
    private fun CameraStep() {
        val rec = recStart > 0
        var now by androidx.compose.runtime.remember { mutableLongStateOf(Clock.now()) }
        LaunchedEffect(rec) { while (rec) { now = Clock.now(); delay(250) } }
        BackHandler { if (rec) stop() else finish() }
        // Bind once the PreviewView of THIS composition exists (after Discard it's a new view).
        LaunchedEffect(camOk, front) { if (camOk) { withFrameNanos { }; bind() } }
        LaunchedEffect(light, front) { applyLight() }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { ctx ->
                PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; previewView = this; gestures(this) }
            }, modifier = Modifier.fillMaxSize())
            // Front light: a thick white frame around the picture lights the face.
            if (light && front) Box(Modifier.fillMaxSize().border(36.dp, Color.White))
            // Focus ring where he tapped: pops in, fades out.
            focusAt?.let { at ->
                val a = androidx.compose.runtime.remember(focusTick) { androidx.compose.animation.core.Animatable(1.4f) }
                val f = androidx.compose.runtime.remember(focusTick) { androidx.compose.animation.core.Animatable(1f) }
                LaunchedEffect(focusTick) {
                    a.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 500f))
                    delay(700); f.animateTo(0f, androidx.compose.animation.core.tween(300))
                }
                val d = androidx.compose.ui.platform.LocalDensity.current
                Box(Modifier.offset { androidx.compose.ui.unit.IntOffset((at.x - with(d) { 32.dp.toPx() }).toInt(), (at.y - with(d) { 32.dp.toPx() }).toInt()) }
                    .size(64.dp).graphicsLayer { scaleX = a.value; scaleY = a.value; alpha = f.value }
                    .border(1.5.dp, Color(0xFFFFD60A), CircleShape))
            }
            // 3 2 1
            if (countdown > 0) androidx.compose.animation.AnimatedContent(countdown, Modifier.align(Alignment.Center), transitionSpec = {
                (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)) + androidx.compose.animation.scaleIn(initialScale = 1.6f)) togetherWith
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150))
            }, label = "count") { n -> Tx("$n", 96.sp, Color.White, FontWeight.SemiBold) }
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                if (!rec) Box(Modifier.align(Alignment.TopStart).size(48.dp).clip(CircleShape).background(Color(0x66000000))
                    .semantics { contentDescription = "Close"; role = Role.Button }
                    .clickable { finish() }, contentAlignment = Alignment.Center) { Tx("✕", 18.sp, Color.White) }
                if (rec) Row(Modifier.align(Alignment.TopCenter).clip(CircleShape).background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(H.Warn)); Spacer(Modifier.size(8.dp))
                    Tx(Diary.fmtLen(now - recStart), 15.sp, Color.White, FontWeight.Medium)
                }
                if (!rec && camOk) Box(Modifier.align(Alignment.TopEnd).size(48.dp).clip(CircleShape).background(Color(0x66000000))
                    .semantics { contentDescription = "Flip camera"; role = Role.Button }
                    .clickable { front = !front }, contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(lt.stillhome.R.drawable.si_flip_camera), null,
                        Modifier.size(24.dp), tint = Color.White)
                }
                if (!rec && camOk) Column(Modifier.align(Alignment.TopEnd).padding(top = 60.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToolButton(if (light) "Light on" else "Light off", light, if (front) "☀" else "ϟ") { light = !light }
                    ToolButton(if (timer) "Timer 3 seconds" else "Timer off", timer, if (timer) "3s" else "◷") { timer = !timer }
                }
                if (!micOk && camOk) Tx("no sound", 13.sp, Color.White, modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = if (rec) 52.dp else 12.dp).clip(CircleShape).background(Color(0x99000000))
                    .clickable { openSettings() }.padding(horizontal = 14.dp, vertical = 13.dp))
                error?.let {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Tx(it, 15.sp, Color.White, modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 10.dp))
                        if (!camOk) Tx("Open settings", 15.sp, H.Bg, FontWeight.Medium, Modifier.clip(CircleShape)
                            .background(H.Ink).clickable { openSettings() }.padding(horizontal = 20.dp, vertical = 13.dp))
                    }
                }
                if (camOk && zoomMax > zoomMin) ZoomChips(Modifier.align(Alignment.BottomCenter).padding(bottom = 108.dp))
                // Big round button: white ring, red dot; while recording the dot turns into a square.
                if (camOk) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).size(80.dp).clip(CircleShape)
                    .border(4.dp, Color.White, CircleShape)
                    .semantics { contentDescription = if (rec) "Stop recording" else "Start recording"; role = Role.Button }
                    .clickable { press() },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(if (rec) 30.dp else 62.dp).clip(if (rec) RoundedCornerShape(6.dp) else CircleShape).background(H.Warn))
                }
            }
        }
    }

    @Composable
    private fun ToolButton(label: String, on: Boolean, glyph: String, onClick: () -> Unit) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(if (on) Color.White else Color(0x66000000))
            .semantics { contentDescription = label; role = Role.Button; selected = on }
            .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Tx(glyph, if (glyph.length > 1) 14.sp else 20.sp, if (on) Color.Black else Color.White, FontWeight.SemiBold)
        }
    }

    /** 0.5x (if the lens can) · 1x · 2x · 5x (if it can). Current zoom shows on the nearest chip, e.g. "1.4x". */
    @Composable
    private fun ZoomChips(modifier: Modifier) {
        val stops = listOf(0.5f, 1f, 2f, 5f).filter { it >= zoomMin - 0.01f && it <= zoomMax + 0.01f }
        if (stops.size < 2) return
        val near = stops.minBy { kotlin.math.abs(it - zoom) }
        Row(modifier.clip(CircleShape).background(Color(0x66000000)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            stops.forEach { st ->
                val on = st == near
                val txt = if (on) fmtZoom(zoom) else fmtZoom(st).removeSuffix("x")
                val sz by androidx.compose.animation.core.animateDpAsState(if (on) 44.dp else 36.dp, label = "zoom")
                Box(Modifier.height(44.dp).width(52.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(sz).clip(CircleShape).background(if (on) Color(0x99000000) else Color(0x33000000))
                        .semantics { contentDescription = "Zoom " + fmtZoom(st); role = Role.Button }
                        .clickable { zoomTo(st) }, contentAlignment = Alignment.Center) {
                        Tx(txt, if (on) 13.sp else 12.sp, if (on) Color(0xFFFFD60A) else Color.White, FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    private fun fmtZoom(z: Float): String {
        val r = Math.round(z * 10) / 10f
        return (if (r == r.toInt().toFloat()) "${r.toInt()}" else "$r") + "x"
    }

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, RecordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Caption + mood for a clip: the "posting" step, used after recording and for Edit. */
@Composable
fun LabelEditor(title: String, thumb: String?, length: Long, caption: String, mood: Int, saveText: String,
                onSave: (String, Int) -> Unit, secondText: String, onSecond: () -> Unit,
                onBack: ((String, Int) -> Unit)? = null) {
    var text by androidx.compose.runtime.remember { mutableStateOf(caption) }
    var m by androidx.compose.runtime.remember { mutableStateOf(mood) }
    // Back keeps what is typed (never wipes the caption).
    if (onBack != null) BackHandler { onBack(text, m) }
    Column(
        Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Tx(title, 24.sp, H.Ink, FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(width = 96.dp, height = 170.dp).clip(RoundedCornerShape(14.dp)).background(H.Card)) {
                if (thumb != null) Thumb(thumb, Modifier.fillMaxSize())
                Tx(Diary.fmtLen(length), 12.sp, Color.White, FontWeight.Medium,
                    Modifier.align(Alignment.BottomStart).padding(6.dp))
            }
            androidx.compose.foundation.text.BasicTextField(
                value = text, onValueChange = { if (it.length <= Diary.MAX_CAPTION) text = it },
                textStyle = androidx.compose.ui.text.TextStyle(color = H.Ink, fontSize = 16.sp, fontFamily = Inter, lineHeight = 22.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(H.Ink),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f).height(170.dp).clip(RoundedCornerShape(14.dp)).background(H.Card).padding(12.dp),
                decorationBox = { inner -> Box { if (text.isEmpty()) Tx("Write a caption…", 16.sp, H.Sub); inner() } },
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tx("Mood", 14.sp, H.Sub, modifier = Modifier.weight(1f))
            Tx("low", 12.sp, H.Sub)
            MoodDots(m) { m = if (it == m) 0 else it }
            Tx("great", 12.sp, H.Sub)
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).height(52.dp).clip(CircleShape).border(1.dp, H.Line, CircleShape).clickable(onClick = onSecond),
                contentAlignment = Alignment.Center) { Tx(secondText, 15.sp, H.Ink, FontWeight.Medium) }
            Box(Modifier.weight(1f).height(52.dp).clip(CircleShape).background(H.Ink).clickable { onSave(text, m) },
                contentAlignment = Alignment.Center) { Tx(saveText, 15.sp, H.Bg, FontWeight.Medium) }
        }
    }
}

/** Five dots, filled up to the pick; 44dp tap area each. */
@Composable
fun MoodDots(mood: Int, onPick: ((Int) -> Unit)?) {
    if (onPick == null) {
        // Small read-only version (grid, player): only the filled dots, on a dark pill so they read on any frame.
        if (mood > 0) Row(Modifier.clip(CircleShape).background(Color(0x66000000)).padding(horizontal = 6.dp, vertical = 4.dp)
            .semantics { contentDescription = "mood $mood of 5" },
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(mood) { Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White)) }
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        (1..5).forEach { i ->
            Box(Modifier.size(44.dp).clip(CircleShape)
                .semantics { contentDescription = "mood $i of 5"; role = Role.Button; selected = i == mood }
                .clickable { onPick(i) }, contentAlignment = Alignment.Center) {
                val on = i <= mood
                Box(Modifier.size(14.dp).clip(CircleShape).background(if (on) H.Ink else Color.Transparent)
                    .then(if (on) Modifier else Modifier.border(1.5.dp, H.Sub, CircleShape)))
            }
        }
    }
}

/** A clip's thumbnail from filesDir/diary, decoded small off the main thread and cached. */
@Composable
fun Thumb(name: String, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp by androidx.compose.runtime.produceState(ThumbCache.get(name), name) {
        if (value == null) value = withContext(Dispatchers.IO) { ThumbCache.load(ctx, name) }
    }
    bmp?.let {
        androidx.compose.foundation.Image(it, null, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

object ThumbCache {
    private val cache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(60)
    fun get(name: String): androidx.compose.ui.graphics.ImageBitmap? = cache.get(name)
    fun load(ctx: Context, name: String): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
        val f = Diary.file(ctx, name)
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
        android.graphics.BitmapFactory.decodeFile(f.path, o)?.asImageBitmap()
    }.getOrNull()?.also { cache.put(name, it) }
}
