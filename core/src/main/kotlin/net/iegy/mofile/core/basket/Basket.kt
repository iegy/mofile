package net.iegy.mofile.core.basket

/**
 * Basket logic: stores references only (no bytes). Rejects duplicate refs. Detects nested items
 * (a folder and one of its descendants) and executes the descendant only once, through its ancestor.
 */
object BasketLogic {
    data class AddResult(val added: List<String>, val duplicates: List<String>)

    fun add(existing: List<String>, incoming: List<String>): AddResult {
        val seen = existing.toMutableSet()
        val added = mutableListOf<String>()
        val dups = mutableListOf<String>()
        for (k in incoming) {
            if (seen.add(k)) added += k else dups += k
        }
        return AddResult(added, dups)
    }

    /**
     * Given item keys and their ancestor chains (excluding self), returns the keys that are covered by another
     * selected folder (so they must not be copied twice).
     */
    fun nestedItems(items: List<String>, ancestorsOf: (String) -> List<String>?): Set<String> {
        val set = items.toSet()
        return items.filter { k -> ancestorsOf(k)?.any { it != k && it in set } == true }.toSet()
    }

    fun forExecution(items: List<String>, ancestorsOf: (String) -> List<String>?): List<String> {
        val nested = nestedItems(items, ancestorsOf)
        return items.filter { it !in nested }
    }
}
