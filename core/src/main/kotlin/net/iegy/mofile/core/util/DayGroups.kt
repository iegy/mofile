package net.iegy.mofile.core.util

import java.util.Calendar
import java.util.TimeZone

/** Groups newest-first items into local calendar days (for "recent files" on the home screen). */
object DayGroups {
    fun dayStart(millis: Long, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).apply {
        timeInMillis = millis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Newest day first, items keep their order inside a day; items without a date form the last group (key null). */
    fun <T> byDay(items: List<T>, zone: TimeZone = TimeZone.getDefault(), modified: (T) -> Long?): List<Pair<Long?, List<T>>> {
        val out = LinkedHashMap<Long?, MutableList<T>>()
        for (it in items) out.getOrPut(modified(it)?.let { m -> dayStart(m, zone) }) { ArrayList() }.add(it)
        return out.entries.sortedByDescending { it.key ?: Long.MIN_VALUE }.map { it.key to it.value }
    }

    /** 0 = today, 1 = yesterday, 2+ = older, relative to [now]. */
    fun daysAgo(dayStart: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): Int {
        val today = dayStart(now, zone)
        if (dayStart >= today) return 0
        val cal = Calendar.getInstance(zone).apply { timeInMillis = today; add(Calendar.DAY_OF_MONTH, -1) }
        return if (dayStart >= cal.timeInMillis) 1 else 2
    }
}
