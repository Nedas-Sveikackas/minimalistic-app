package lt.stillhome.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pure math for the dial, kept apart so it can be unit tested. Angles: 0 = 12 o'clock, clockwise, in degrees. */
object ClockMath {
    /** 24 h dial: outer ring 12, 1..11; inner ring 00, 13..23. */
    fun hourAt(deg: Double, inner: Boolean): Int {
        val slot = ((deg / 30.0).roundToInt() % 12 + 12) % 12      // 0..11, 0 = top
        return if (inner) (if (slot == 0) 0 else slot + 12) else (if (slot == 0) 12 else slot)
    }
    /** Minutes: any minute when dragging, snapped to 5 on a plain tap. */
    fun minuteAt(deg: Double, snap5: Boolean): Int {
        val m = ((deg / 6.0).roundToInt() % 60 + 60) % 60
        return if (snap5) ((m + 2) / 5 * 5) % 60 else m
    }
    fun angleOf(dx: Float, dy: Float): Double {
        val a = atan2(dx.toDouble(), -dy.toDouble()) * 180 / PI
        return (a + 360) % 360
    }
}

/**
 * Tap the time to open a clock: pick the hour on the dial, it jumps to minutes, pick those, Done.
 * [v] and the result are minutes of the day (0..1439).
 */
@Composable
fun ClockPicker(v: Int, onDismiss: () -> Unit, onDone: (Int) -> Unit) {
    var h by remember { mutableIntStateOf(v / 60) }
    var m by remember { mutableIntStateOf(v % 60) }
    var minutes by remember { mutableStateOf(false) }   // false = picking hours
    val bg = Color(0xFF161616); val face = Color(0xFF242424); val dim = Color(0xFF8A8A8A)

    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(bg).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            // big HH : MM, each part tappable to go back to it
            Row(verticalAlignment = Alignment.CenterVertically) {
                Part("%02d".format(h), !minutes) { minutes = false }
                Text(":", color = White, fontSize = 44.sp, fontFamily = Inter, modifier = Modifier.padding(horizontal = 6.dp))
                Part("%02d".format(m), minutes) { minutes = true }
            }
            Text(if (minutes) "Pick the minutes" else "Pick the hour", color = dim, fontSize = 13.sp, fontFamily = Inter,
                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))

            val ctx = androidx.compose.ui.platform.LocalContext.current
            val face1 = remember { androidx.core.content.res.ResourcesCompat.getFont(ctx, lt.stillhome.R.font.inter_regular) }
            val face2 = remember { androidx.core.content.res.ResourcesCompat.getFont(ctx, lt.stillhome.R.font.inter_semibold) }
            val density = LocalDensity.current
            val textPx = with(density) { 15.sp.toPx() }
            val smallPx = with(density) { 13.sp.toPx() }
            Box(Modifier.size(272.dp)
                .pointerInput(minutes) {
                    fun pick(o: Offset, tap: Boolean) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val dx = o.x - c.x; val dy = o.y - c.y
                        val deg = ClockMath.angleOf(dx, dy)
                        if (minutes) m = ClockMath.minuteAt(deg, snap5 = tap)
                        else h = ClockMath.hourAt(deg, inner = hypot(dx, dy) < size.width * 0.30f)
                    }
                    detectTapGestures { o -> pick(o, tap = true); if (!minutes) minutes = true }
                }
                .pointerInput(minutes) {
                    detectDragGestures(
                        onDragStart = { o ->
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val deg = ClockMath.angleOf(o.x - c.x, o.y - c.y)
                            if (minutes) m = ClockMath.minuteAt(deg, false)
                            else h = ClockMath.hourAt(deg, hypot(o.x - c.x, o.y - c.y) < size.width * 0.30f)
                        },
                        onDragEnd = { if (!minutes) minutes = true },
                    ) { change, _ ->
                        val o = change.position
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val deg = ClockMath.angleOf(o.x - c.x, o.y - c.y)
                        if (minutes) m = ClockMath.minuteAt(deg, false)
                        else h = ClockMath.hourAt(deg, hypot(o.x - c.x, o.y - c.y) < size.width * 0.30f)
                    }
                }) {
                Canvas(Modifier.size(272.dp)) {
                    val c = center; val r = size.minDimension / 2
                    drawCircle(face, r, c)
                    val outerR = r * 0.80f; val innerR = r * 0.52f; val dot = r * 0.14f
                    // hand to the selected value
                    val (selDeg, selR) = if (minutes) m * 6.0 to outerR
                        else (h % 12) * 30.0 to (if (h == 0 || h > 12) innerR else outerR)
                    val rad = selDeg * PI / 180
                    val tip = Offset(c.x + (selR * sin(rad)).toFloat(), c.y - (selR * cos(rad)).toFloat())
                    drawLine(White, c, tip, strokeWidth = 3f)
                    drawCircle(White, 6f, c)
                    drawCircle(White, dot, tip)
                    val paint = android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER }
                    fun label(s: String, deg: Double, rr: Float, px: Float, selected: Boolean, color: Int) {
                        val a = deg * PI / 180
                        val x = c.x + (rr * sin(a)).toFloat(); val y = c.y - (rr * cos(a)).toFloat()
                        paint.textSize = px
                        paint.color = if (selected) android.graphics.Color.BLACK else color
                        paint.typeface = if (selected) face2 else face1
                        drawContext.canvas.nativeCanvas.drawText(s, x, y + px * 0.35f, paint)
                    }
                    if (minutes) {
                        for (i in 0 until 12) {
                            val mm = i * 5
                            label("%02d".format(mm), i * 30.0, outerR, textPx, mm == m, android.graphics.Color.WHITE)
                        }
                    } else {
                        for (i in 0 until 12) {
                            val outer = if (i == 0) 12 else i
                            val inner = if (i == 0) 0 else i + 12
                            label("$outer", i * 30.0, outerR, textPx, outer == h, android.graphics.Color.WHITE)
                            label("%02d".format(inner), i * 30.0, innerR, smallPx, inner == h, 0xFFAAAAAA.toInt())
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Btn("Cancel", dim, onDismiss)
                Spacer(Modifier.size(8.dp))
                Btn("Done", White) { onDone(h * 60 + m) }
            }
        }
    }
}

@Composable private fun Part(s: String, on: Boolean, onClick: () -> Unit) =
    Box(Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Color(0xFF333333) else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 2.dp)) {
        Text(s, color = if (on) White else Color(0xFF8A8A8A), fontSize = 44.sp, fontWeight = FontWeight.Medium, fontFamily = Inter)
    }

@Composable private fun Btn(s: String, color: Color, onClick: () -> Unit) =
    Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClick = onClick)
        .padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Text(s, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium, fontFamily = Inter)
    }
