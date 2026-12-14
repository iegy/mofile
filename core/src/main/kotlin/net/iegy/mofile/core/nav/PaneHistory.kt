package net.iegy.mofile.core.nav

/**
 * Browsing history of one browser pane. Each pane has its own instance, so two panes never share
 * Back or the quick switch.
 *
 * - [record] is called when the pane leaves [from] for a new place. Back steps through these.
 * - [previous] is the place shown just before the current one, however the pane got here
 *   (open, up, back or switch), so the quick switch always toggles between the last two places.
 * - [same] decides whether two entries are the same place (labels can differ while a folder loads).
 */
class PaneHistory<T : Any>(private val max: Int = 50, private val same: (T, T) -> Boolean = { a, b -> a == b }) {
    private val stack = ArrayDeque<T>()

    var previous: T? = null
        private set

    val size: Int get() = stack.size

    /** The pane moved from [from] to [to]. With [push] false (Back, or Up reached through Back) nothing is added to Back. */
    fun moved(from: T, to: T, push: Boolean) {
        if (same(from, to)) return
        if (push) {
            stack.addLast(from)
            while (stack.size > max) stack.removeFirst()
        }
        previous = from
    }

    /** Where Back goes from [current]: the newest entry that is a different place, or null when the history is used up. */
    fun popBack(current: T): T? {
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (!same(v, current)) return v
        }
        return null
    }

    /** Drops every entry for [place], for example after its storage was removed. */
    fun forget(place: T) {
        stack.removeAll { same(it, place) }
        previous?.let { if (same(it, place)) previous = null }
    }
}
