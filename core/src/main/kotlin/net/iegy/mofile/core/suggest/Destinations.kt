package net.iegy.mofile.core.suggest

import net.iegy.mofile.core.naming.Category

data class DestinationUse(
    val destKey: String,
    val category: Category?,
    val count: Int,
    val lastUsed: Long,
    val pinned: Boolean,
    val valid: Boolean,
)

enum class SuggestionReason { PINNED, FREQUENT_FOR_TYPE, LAST_USED_FOR_TYPE, RECENT }

data class Suggestion(val destKey: String, val reason: SuggestionReason, val category: Category?)

object DestinationRanker {
    /** Up to [max] valid suggestions: pinned, then frequent for this type, then last used for this type, then recent. Never moves anything. */
    fun suggest(history: List<DestinationUse>, category: Category?, max: Int = 3): List<Suggestion> {
        val out = LinkedHashMap<String, Suggestion>()
        val valid = history.filter { it.valid }
        valid.filter { it.pinned }.sortedByDescending { it.lastUsed }.forEach { out.putIfAbsent(it.destKey, Suggestion(it.destKey, SuggestionReason.PINNED, null)) }
        if (category != null) {
            val forType = valid.filter { it.category == category }
            forType.sortedWith(compareByDescending<DestinationUse> { it.count }.thenByDescending { it.lastUsed }).firstOrNull()
                ?.let { out.putIfAbsent(it.destKey, Suggestion(it.destKey, SuggestionReason.FREQUENT_FOR_TYPE, category)) }
            forType.maxByOrNull { it.lastUsed }?.let { out.putIfAbsent(it.destKey, Suggestion(it.destKey, SuggestionReason.LAST_USED_FOR_TYPE, category)) }
        }
        valid.sortedByDescending { it.lastUsed }.forEach { out.putIfAbsent(it.destKey, Suggestion(it.destKey, SuggestionReason.RECENT, it.category)) }
        return out.values.take(max)
    }
}
