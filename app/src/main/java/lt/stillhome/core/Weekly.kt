package lt.stillhome.core

import lt.stillhome.App
import lt.stillhome.data.EventRow
import lt.stillhome.data.Store
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate

/** One saved weekly review (EventRow type "weekly", JSON text). goals = last week's goals with done state. */
data class WeekReview(val time: Long, val day: String, val scores: List<Int>, val notes: List<String>,
                      val goals: List<Pair<String, Boolean>>, val next: List<String>, val avgMin: Int)

/**
 * The weekly review: when it opens, the 1 h skip, this week's goals and the saved history.
 * Settings keys weekly.* (day 1-7, time = minute of day, mode week/day); state keys review.* (Settings housekeeping).
 */
object Weekly {
    val aspects = listOf("Productivity", "Phone time", "Mood")
    const val SKIP_MS = 3_600_000L

    fun day(): DayOfWeek = DayOfWeek.of(Store.int("weekly.day", 6).coerceIn(1, 7))
    fun time(): Int = Store.int("weekly.time", 18 * 60).coerceIn(0, 1439)
    fun duringWeek() = Store.str("weekly.mode", "week") == "week"
    fun goals() = Store.list("review.goals")
    fun done() = Store.list("review.done").toSet()
    fun tick(g: String) { val d = done(); Store.setList("review.done", goals().filter { if (it == g) it !in d else it in d }) }
    fun addGoal(g: String) { val t = g.replace('\n', ' ').trim(); if (t.isNotEmpty() && t !in goals()) Store.setList("review.goals", goals() + t) }
    fun removeGoal(g: String) = Store.setAll(mapOf("review.goals" to (goals() - g).joinToString("\n"), "review.done" to (done() - g).joinToString("\n")))

    /** The latest review moment (chosen day + time) at or before [now]. */
    fun lastReviewAt(now: Long): Long {
        val d = Clock.date(now)
        val back = ((d.dayOfWeek.value - day().value + 7) % 7).toLong()
        val at = Clock.startOfDay(d.minusDays(back)) + time() * 60_000L
        return if (at <= now) at else Clock.startOfDay(d.minusDays(back + 7)) + time() * 60_000L
    }

    /** When the review last opened. Old values were a date ("2026-11-01"); never shown = setup time, so it waits for the next review moment. */
    private fun shownAt(): Long = Store.get("review.shown").let { v ->
        v?.toLongOrNull() ?: v?.let { try { Clock.startOfDay(LocalDate.parse(it)) } catch (_: Exception) { 0L } } ?: Store.long("setupAt", 0)
    }

    /** A review moment has passed since it last opened (a missed one still fires later), once per review period. */
    fun due(now: Long): Boolean = shownAt() < lastReviewAt(now)
    /** Day or time changed: a review that's open now waits for the new moment (answers so far are kept). */
    fun reschedule(now: Long = Clock.now()) = Store.setAll(mapOf("review.shown" to "$now", "review.pending" to null, "review.skip" to null))
    fun markShown(now: Long) = Store.setAll(mapOf("review.shown" to "$now", "review.pending" to Clock.day(now), "review.skip" to null))

    /** Unfinished answers, kept across Skip and the activity being killed. d = goals marked done, t = the typed new goal. */
    fun draft(): JSONObject? = Store.get("review.draft")?.let { try { JSONObject(it) } catch (_: Exception) { null } }
    fun saveDraft(scores: List<Int>, notes: List<String>, next: List<String>, done: List<String>, typed: String, durable: Boolean = false) {
        val v = JSONObject().put("s", JSONArray(scores)).put("n", JSONArray(notes)).put("x", JSONArray(next)).put("d", JSONArray(done)).put("t", typed).toString()
        if (durable) Store.setDurable("review.draft", v) else Store.set("review.draft", v)
    }

    fun skipped(now: Long = Clock.now()) = Store.long("review.skip", 0) > now
    fun skip() = Store.setDurable("review.skip", (Clock.now() + SKIP_MS).toString())
    /** The skip hour just ran out: clear it (true = open the review again now). */
    fun skipOver(now: Long): Boolean = (Store.get("review.skip") != null && !skipped(now)).also { if (it) Store.set("review.skip", null) }
    /** The review should be on screen now. */
    fun showNow(now: Long = Clock.now()) = Store.get("review.pending") != null && !skipped(now)

    fun save(r: WeekReview) {
        val o = JSONObject().put("day", r.day).put("scores", JSONArray(r.scores)).put("notes", JSONArray(r.notes)).put("avgMin", r.avgMin)
            .put("goals", JSONArray(r.goals.map { JSONObject().put("t", it.first).put("d", it.second) }))
            .put("next", JSONArray(r.next))
        App.db.dao().insertEvent(EventRow(time = r.time, type = "weekly", text = o.toString()))
        Store.setAll(mapOf("review.goals" to r.next.joinToString("\n"), "review.done" to null, "review.pending" to null, "review.skip" to null, "review.draft" to null))
    }

    fun history(): List<WeekReview> = App.db.dao().events("weekly", 1000).mapNotNull { e ->
        try {
            val o = JSONObject(e.text)
            fun strs(a: JSONArray) = List(a.length()) { a.getString(it) }
            val s = o.getJSONArray("scores"); val g = o.getJSONArray("goals")
            WeekReview(e.time, o.optString("day", Clock.day(e.time)), List(s.length()) { s.getInt(it) }, strs(o.getJSONArray("notes")),
                List(g.length()) { g.getJSONObject(it).let { x -> x.getString("t") to x.getBoolean("d") } }, strs(o.getJSONArray("next")), o.optInt("avgMin"))
        } catch (_: Exception) { null }
    }
}
