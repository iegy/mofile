package net.iegy.mofile.core

import net.iegy.mofile.core.util.DayGroups
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DayGroupsTest {
    private val cairo = TimeZone.getTimeZone("Africa/Cairo")
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0) =
        Calendar.getInstance(cairo).apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis

    @Test fun groupsNewestDayFirstAndKeepsOrderInsideADay() {
        val items = listOf(
            "late" to at(2026, 12, 15, 23, 50),
            "early" to at(2026, 12, 15, 0, 5),
            "yesterday" to at(2026, 12, 14, 22, 0),
            "undated" to null,
            "old" to at(2026, 11, 2, 9, 0),
        )
        val g = DayGroups.byDay(items, cairo) { it.second }
        assertEquals(listOf(listOf("late", "early"), listOf("yesterday"), listOf("old"), listOf("undated")), g.map { p -> p.second.map { it.first } })
        assertEquals(null, g.last().first)
    }

    @Test fun daysAgoUsesLocalMidnight() {
        val now = at(2026, 12, 15, 0, 30)
        assertEquals(0, DayGroups.daysAgo(DayGroups.dayStart(at(2026, 12, 15, 0, 1), cairo), now, cairo))
        assertEquals(1, DayGroups.daysAgo(DayGroups.dayStart(at(2026, 12, 14, 23, 59), cairo), now, cairo))
        assertEquals(2, DayGroups.daysAgo(DayGroups.dayStart(at(2026, 12, 13, 12, 0), cairo), now, cairo))
    }
}
