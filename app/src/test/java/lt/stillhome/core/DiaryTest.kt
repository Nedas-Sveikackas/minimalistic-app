package lt.stillhome.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiaryTest {
    @Test fun onlyTodayCanRecord() {
        assertTrue(Diary.canRecord("2026-11-19", "2026-11-19"))
        assertFalse(Diary.canRecord("2026-11-18", "2026-11-19"))
        assertFalse(Diary.canRecord("2026-11-20", "2026-11-19"))
        assertFalse(Diary.canRecord("", "2026-11-19"))
    }

    @Test fun lengthFormat() {
        assertEquals("0:00", Diary.fmtLen(0))
        assertEquals("0:00", Diary.fmtLen(-5000))
        assertEquals("0:01", Diary.fmtLen(600))
        assertEquals("0:07", Diary.fmtLen(7_000))
        assertEquals("1:05", Diary.fmtLen(65_000))
        assertEquals("59:59", Diary.fmtLen(3_599_000))
        assertEquals("1:00:00", Diary.fmtLen(3_600_000))
        assertEquals("1:02:03", Diary.fmtLen(3_723_000))
    }

    @Test fun captionIsTrimmedAndCapped() {
        assertEquals("", Diary.cleanCaption("   \n  "))
        assertEquals("gym day", Diary.cleanCaption("  gym\n\n  day  "))
        assertEquals(Diary.MAX_CAPTION, Diary.cleanCaption("a".repeat(400)).length)
        assertEquals("ačiū šiandien", Diary.cleanCaption("ačiū   šiandien"))
    }

    @Test fun clipNamesAreUniquePerMillisecond() {
        assertEquals("clip_123", Diary.newName(123))
        assertTrue(Diary.newName(1) != Diary.newName(2))
    }

    @Test fun clipTimeComesFromTheName() {
        assertEquals(1763590000123L, Diary.timeOf("clip_1763590000123.mp4"))
        assertEquals(null, Diary.timeOf("clip_1763590000123.jpg"))
        assertEquals(null, Diary.timeOf("notes.mp4"))
        assertEquals(null, Diary.timeOf(""))
    }

    @Test fun orphansAreOnlyOldClipsWithNoRow() {
        val files = listOf("clip_1000.mp4", "clip_1000.jpg", "clip_2000.mp4", "clip_90000.mp4", "junk.mp4")
        // 2000 has a row, 90000 is still being written (younger than a minute), jpg and junk are not clips
        assertEquals(listOf("clip_1000.mp4"), Diary.orphans(files, setOf("clip_2000.mp4"), now = 100_000L))
        assertEquals(emptyList<String>(), Diary.orphans(emptyList(), emptySet(), now = 100_000L))
    }
}
