package lt.stillhome.core

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.File

/**
 * Video diary (tap the weekday on Home). Clips live in filesDir/diary: private, never in the gallery,
 * gone if the app is uninstalled. Only today can get new clips; past days can be watched, relabelled, deleted.
 */
object Diary {
    /** Journal day: resets at 04:00, same as the daily essay. */
    fun day(now: Long = Clock.now()): String = Essay.day(now)

    fun canRecord(day: String, today: String = day()) = day == today

    const val MAX_CAPTION = 150
    fun cleanCaption(s: String) = s.replace(Regex("\\s+"), " ").trim().take(MAX_CAPTION)

    /** 0:07, 1:05, 12:00, 1:02:03 */
    fun fmtLen(ms: Long): String {
        val t = (ms.coerceAtLeast(0) + 500) / 1000
        val h = t / 3600; val m = t % 3600 / 60; val sec = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    fun dir(ctx: Context) = File(ctx.filesDir, "diary").apply { mkdirs() }
    fun file(ctx: Context, name: String) = File(dir(ctx), name)
    fun newName(now: Long = Clock.now()) = "clip_$now"

    /** Frame ~1 s in (or the first one) as a jpg next to the clip; returns its length too. */
    fun finish(ctx: Context, name: String): Pair<String, Long>? = runCatching {
        val video = file(ctx, "$name.mp4")
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(video.path)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = r.getScaledFrameAtTime(minOf(1_000_000L, dur * 500), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 540, 960)
                ?: r.getFrameAtTime(0) ?: r.frameAtTime
            val thumb = "$name.jpg"
            frame?.let { b -> file(ctx, thumb).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 82, it) } }
            thumb to dur
        } finally { r.release() }
    }.getOrNull()

    /** Below this, recording is blocked (no length limit, ~5-6 MB a minute at 720p). */
    const val MIN_FREE = 500L * 1024 * 1024
    fun spaceOk(ctx: Context) = dir(ctx).usableSpace >= MIN_FREE

    /** clip_<ms>.mp4 -> its start time, or null for anything else. */
    fun timeOf(file: String): Long? = Regex("""^clip_(\d+)\.mp4$""").find(file)?.groupValues?.get(1)?.toLongOrNull()

    /** Clips with no row (app killed between recording and saving) that should be turned into rows. */
    fun orphans(files: List<String>, known: Collection<String>, now: Long, settleMs: Long = 60_000L): List<String> =
        files.filter { it !in known && timeOf(it)?.let { t -> now - t > settleMs } == true }

    /** Give every orphan clip a row (empty caption) so it shows up and can be deleted. Run off the main thread. */
    fun adoptOrphans(ctx: Context) {
        val dao = lt.stillhome.App.db.dao()
        val files = dir(ctx).list()?.toList() ?: return
        for (f in orphans(files, dao.videoFiles().toSet(), Clock.now())) {
            val name = f.removeSuffix(".mp4"); val t = timeOf(f) ?: continue
            val r = finish(ctx, name)
            if (r == null || r.second <= 0) { file(ctx, f).delete(); file(ctx, "$name.jpg").delete(); continue }
            dao.insertVideo(lt.stillhome.data.VideoRow(day = day(t), time = t, file = f, thumb = r.first, durMs = r.second))
        }
    }

    fun deleteFiles(ctx: Context, file: String, thumb: String) {
        file(ctx, file).delete(); file(ctx, thumb).delete()
    }
}
