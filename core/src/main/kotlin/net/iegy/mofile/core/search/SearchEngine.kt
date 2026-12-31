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

/** Collects matches page by page, so a search over a whole phone keeps only what matched and has no result limit. */
class SearchCollector(private val q: ParsedQuery, private val now: Instant, private val zone: ZoneId) {
    private val buckets = Array(3) { ArrayList<SearchCandidate>() }

    fun add(c: SearchCandidate): Boolean {
        val r = SearchEngine.matches(c, q, now, zone) ?: return false
        return buckets[r.ordinal].add(c)
    }

    fun results(): List<SearchCandidate> =
        buckets.flatMap { b -> b.sortedByDescending { it.modified ?: Long.MIN_VALUE } }
}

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
        val byName = if (q.words.isEmpty()) null else rank(c.searchKey, q.words)
        val byChips = if (q.chips.isEmpty()) null else matchChips(c, q, now, zone)
        return listOfNotNull(byName, byChips).minByOrNull { it.ordinal }
    }

    private fun matchChips(c: SearchCandidate, q: ParsedQuery, now: Instant, zone: ZoneId): MatchRank? {
        // "Today" or "WhatsApp" asks for files; a folder comes up only when its name was asked for.
        if (c.isDirectory && q.chips.none { it is Chip.Name || it is Chip.Literal }) return null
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
    fun search(candidates: Sequence<SearchCandidate>, q: ParsedQuery, now: Instant, zone: ZoneId): List<SearchCandidate> =
        SearchCollector(q, now, zone).apply { candidates.forEach { add(it) } }.results()

    /** What the index can be narrowed to before matching: a piece of text every match must hold, or null for all rows. */
    fun prefilter(q: ParsedQuery): String? =
        q.chips.filterIsInstance<Chip.Name>().maxByOrNull { it.term.length }?.term
            ?: q.chips.filterIsInstance<Chip.Literal>().firstOrNull()?.let { ArabicNormalizer.normalize(it.phrase) }
            ?: if (q.chips.isEmpty()) q.words.maxByOrNull { it.length } else null

    /** Category set used by home shortcuts. */
    fun categoryQuery(category: Category): ParsedQuery = ParsedQuery("", listOf(Chip.Type(category)))
}
