package net.iegy.mofile.core.search

import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Minimal searchable record (mirrors the IndexedEntry contract). */
data class SearchCandidate(
    val key: String,
    val name: String,
    val searchKey: String,
    val path: String,
    val mime: String?,
    val size: Long?,
    val modified: Long?,
    val isDirectory: Boolean,
)

enum class MatchRank { EXACT, PREFIX, CONTAINS }

data class TimeRange(val fromInclusive: Long?, val toExclusive: Long?)

object SearchEngine {

    /** Rank of a name match: exact, then prefix (of name or a word), then any substring. Null = no match. */
    fun rank(searchKey: String, terms: List<String>): MatchRank? {
        if (terms.isEmpty()) return MatchRank.CONTAINS
        var worst = MatchRank.EXACT
        val base = searchKey.substringBeforeLast('.', searchKey)
        for (t in terms) {
            val r = when {
                searchKey == t || base == t -> MatchRank.EXACT
                searchKey.startsWith(t) || searchKey.split(' ', '_', '-', '.', '(', ')').any { it.startsWith(t) } -> MatchRank.PREFIX
                searchKey.contains(t) -> MatchRank.CONTAINS
                else -> return null
            }
            if (r.ordinal > worst.ordinal) worst = r
        }
        return worst
    }

    fun range(kind: RelativeDate, days: Int, now: Instant, zone: ZoneId, firstDayOfWeek: DayOfWeek = DayOfWeek.SATURDAY): TimeRange {
        val today: LocalDate = now.atZone(zone).toLocalDate()
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        return when (kind) {
            RelativeDate.TODAY -> TimeRange(start(today), start(today.plusDays(1)))
            RelativeDate.YESTERDAY -> TimeRange(start(today.minusDays(1)), start(today))
            RelativeDate.LAST_N_DAYS -> TimeRange(start(today.minusDays((days - 1).toLong())), start(today.plusDays(1)))
            RelativeDate.THIS_WEEK -> TimeRange(start(today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))), start(today.plusDays(1)))
            RelativeDate.THIS_MONTH -> TimeRange(start(today.withDayOfMonth(1)), start(today.plusDays(1)))
            RelativeDate.OLDER_THAN_N_DAYS -> TimeRange(null, start(today.minusDays(days.toLong())))
        }
    }

    /**
     * Evaluates all chips against a candidate. Date chips are relative and computed against [now] every time,
     * so a saved filter opened on another day is re-evaluated.
     */
    fun matches(c: SearchCandidate, q: ParsedQuery, now: Instant, zone: ZoneId): MatchRank? {
        val terms = q.chips.filterIsInstance<Chip.Name>().map { it.term }
        val rank = rank(c.searchKey, terms) ?: return null
        val category = FileNames.category(c.name, c.mime, c.isDirectory)
        val types = q.chips.filterIsInstance<Chip.Type>().map { it.category }.toSet()
        if (types.isNotEmpty() && category !in types) return null
        val exts = q.chips.filterIsInstance<Chip.Extension>().map { it.ext }.toSet()
        if (exts.isNotEmpty()) {
            val e = FileNames.extension(c.name)
            if (e == null || e !in exts) return null
        }
        for (chip in q.chips) {
            when (chip) {
                is Chip.Size -> {
                    val s = c.size ?: return null // unknown size never satisfies a size filter
                    if (c.isDirectory) return null
                    if (chip.op == SizeOp.GREATER && s <= chip.bytes) return null
                    if (chip.op == SizeOp.LESS && s >= chip.bytes) return null
                }
                is Chip.Date -> {
                    val m = c.modified ?: return null
                    val r = range(chip.kind, chip.days, now, zone)
                    if (r.fromInclusive != null && m < r.fromInclusive) return null
                    if (r.toExclusive != null && m >= r.toExclusive) return null
                }
                is Chip.PathHint -> if (!ArabicNormalizer.normalize(c.path).contains(chip.hint)) return null
                is Chip.Literal -> if (!c.name.contains(chip.phrase)) return null
                else -> Unit
            }
        }
        return rank
    }

    /** Sorted results: exact, prefix, contains; then newest. Stable. */
    fun search(
        candidates: Sequence<SearchCandidate>, q: ParsedQuery, now: Instant, zone: ZoneId,
        limit: Int = 500, newestFirst: Boolean = false,
    ): List<SearchCandidate> {
        if (q.isEmpty || limit <= 0) return emptyList()
        val best = if (q.chips.any { it is Chip.Name }) MatchRank.EXACT else MatchRank.CONTAINS
        val buckets = Array(MatchRank.entries.size) { ArrayList<SearchCandidate>() }
        for (c in candidates) {
            val r = matches(c, q, now, zone) ?: continue
            val bucket = buckets[r.ordinal]
            if (!newestFirst || bucket.size < limit) bucket.add(c)
            if (newestFirst && r == best && bucket.size == limit) break
        }
        val cmp = compareByDescending<SearchCandidate> { it.modified ?: Long.MIN_VALUE }
        return buckets.flatMap { it.sortedWith(cmp) }.take(limit)
    }

    /** Category set used by home shortcuts. */
    fun categoryQuery(category: Category): ParsedQuery = ParsedQuery("", listOf(Chip.Type(category)))
}
