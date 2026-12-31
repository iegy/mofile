package net.iegy.mofile.core.search

import net.iegy.mofile.core.naming.Category

enum class SizeOp { GREATER, LESS }

/** Relative date ranges, re-evaluated against "now" whenever a saved filter is opened. */
enum class RelativeDate { TODAY, YESTERDAY, LAST_N_DAYS, THIS_WEEK, THIS_MONTH, OLDER_THAN_N_DAYS }

sealed interface Chip {
    data class Type(val category: Category) : Chip
    data class Size(val op: SizeOp, val bytes: Long) : Chip
    data class Date(val kind: RelativeDate, val days: Int = 0) : Chip
    data class Extension(val ext: String) : Chip
    /** Path-name hint (e.g. WhatsApp). This is a folder-name match, not proof of the sender. */
    data class PathHint(val hint: String) : Chip
    data class Name(val term: String) : Chip
    data class Literal(val phrase: String) : Chip
}

data class ParsedQuery(
    val raw: String,
    val chips: List<Chip>,
    /** true if the text contained a destructive verb (e.g. "احذف"); it is ignored, never turned into an action. */
    val ignoredDestructiveVerb: Boolean = false,
    /**
     * Every word as typed. A file whose name holds all of them always matches, so a word the parser reads as a
     * filter ("camera", "صور") can never hide a file that is simply called that.
     */
    val words: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = chips.isEmpty() && words.isEmpty()
    /** Editing the chips means the person wants exactly the chips that are left. */
    fun without(chip: Chip): ParsedQuery = copy(chips = chips - chip, words = emptyList())

    companion object {
        const val SCHEMA_VERSION = 1
        val EMPTY = ParsedQuery("", emptyList())
    }
}
