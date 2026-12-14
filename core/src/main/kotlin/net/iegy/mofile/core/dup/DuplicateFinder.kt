package net.iegy.mofile.core.dup

import net.iegy.mofile.core.util.safeAdd

data class DupCandidate(
    val key: String,
    /** identity used to detect two refs pointing at the same physical file (e.g. uri vs path). */
    val identity: String,
    val size: Long,
)

data class DupGroup(val size: Long, val members: List<DupCandidate>) {
    /** Possible savings if all but one copy are removed. */
    val potentialSavings: Long get() = if (members.size < 2) 0 else size * (members.size - 1)
}

/**
 * Confirmed duplicates: equal size -> quick sample (exclusion only) -> full SHA-256 -> final byte compare.
 * Zero-byte files and unverifiable files are excluded. Two refs to the same identity are not copies.
 */
class DuplicateFinder(
    private val sampleHash: (DupCandidate) -> String?,
    private val fullHash: (DupCandidate) -> String?,
    private val bytesEqual: (DupCandidate, DupCandidate) -> Boolean?,
    private val isCancelled: () -> Boolean = { false },
) {
    fun find(all: List<DupCandidate>): List<DupGroup> {
        val unique = all.filter { it.size > 0 }.distinctBy { it.identity }
        val groups = mutableListOf<DupGroup>()
        for ((size, sameSize) in unique.groupBy { it.size }) {
            if (sameSize.size < 2 || isCancelled()) continue
            val bySample = sameSize.groupBy { sampleHash(it) }.filterKeys { it != null }.values.filter { it.size > 1 }
            for (sg in bySample) {
                if (isCancelled()) return groups
                val byFull = sg.groupBy { fullHash(it) }.filterKeys { it != null }.values.filter { it.size > 1 }
                for (fg in byFull) {
                    // final byte comparison against the first member; unverifiable members are excluded
                    val anchor = fg.first()
                    val confirmed = mutableListOf(anchor)
                    for (other in fg.drop(1)) if (bytesEqual(anchor, other) == true) confirmed += other
                    if (confirmed.size > 1) groups += DupGroup(size, confirmed)
                }
            }
        }
        return groups.sortedByDescending { it.potentialSavings }
    }

    companion object {
        fun totalSavings(groups: List<DupGroup>): Long = groups.fold(0L) { acc, g -> safeAdd(acc, g.potentialSavings) }
    }
}
