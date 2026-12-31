package net.iegy.mofile.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.iegy.mofile.MoFileApp
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.naming.NaturalOrder
import net.iegy.mofile.core.nav.PaneHistory
import net.iegy.mofile.data.Prefs
import net.iegy.mofile.data.SortBy
import net.iegy.mofile.storage.engine.TrashManager

data class BrowserState(
    val location: NodeRef? = null,
    val source: Source? = null,
    val entries: List<Entry> = emptyList(),
    /** [entries] as shown: hidden files left out and sorted. Worked out off the main thread. */
    val shown: List<Entry> = emptyList(),
    val loading: Boolean = false,
    val error: ErrorCode? = null,
    val crumbs: List<Pair<NodeRef, String>> = emptyList(),
    val selection: Set<String> = emptySet(),
    val anchor: String? = null,
    /** The most recent other folder visited in this pane, for the quick switch button. */
    val switchTarget: Visit? = null,
)

/** A folder this pane showed earlier. [ref] null means the places list. */
data class Visit(val ref: NodeRef?, val label: String?)

/** One browser pane (two exist on wide screens). Keeps location, selection and scroll per folder. */
class BrowserVm(app: Application) : AndroidViewModel(app) {
    val c = (app as MoFileApp).container
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()
    private val scroll = HashMap<String, Pair<Int, Int>>()
    private var loadJob: Job? = null
    /** This pane's own browsing history (independent of the other pane). Capped so it cannot grow without end. */
    private val history = PaneHistory<Visit>(MAX_HISTORY) { a, b -> a.ref == b.ref }

    init {
        viewModelScope.launch {
            c.settings.prefs.map { listOf(it.sortBy, it.descending, it.foldersFirst, it.showHidden) }.distinctUntilChanged().drop(1).collect {
                while (true) {
                    val from = _state.value.entries
                    val list = arrange(from, c.settings.current)
                    if (_state.value.entries === from) { _state.update { it.copy(shown = list) }; break }
                }
            }
        }
    }

    fun savedScroll(ref: NodeRef?): Pair<Int, Int> = scroll[ref?.key() ?: "places"] ?: (0 to 0)
    fun saveScroll(ref: NodeRef?, index: Int, offset: Int) { scroll[ref?.key() ?: "places"] = index to offset }

    /** Opens [ref] and remembers the current folder in this pane's history. */
    fun open(ref: NodeRef?) = go(ref, record = true)

    private fun go(ref: NodeRef?, record: Boolean) {
        val cur = _state.value
        // Label only when the crumbs already belong to this folder (they lag while a folder loads).
        val leaving = Visit(cur.location, cur.crumbs.lastOrNull()?.takeIf { it.first == cur.location }?.second)
        history.moved(leaving, Visit(ref, null), push = record)
        _state.update {
            it.copy(
                location = ref, selection = emptySet(), anchor = null, error = null,
                entries = if (it.location == ref) it.entries else emptyList(),
                shown = if (it.location == ref) it.shown else emptyList(),
                crumbs = if (it.location == ref) it.crumbs else emptyList(),
                source = if (it.location == ref) it.source else null,
                switchTarget = history.previous,
            )
        }
        reload()
    }

    /** Back: the previous folder of this pane, else the parent. Returns false when there is nowhere to go. */
    fun back(): Boolean {
        val v = history.popBack(Visit(_state.value.location, null)) ?: return up(record = false)
        go(v.ref, record = false)
        return true
    }

    /** Quick switch between the last two folders of this pane. */
    fun switchBack() {
        val t = _state.value.switchTarget ?: return
        open(t.ref)
    }

    @Synchronized
    fun reload() {
        loadJob?.cancel()
        val ref = _state.value.location ?: run { _state.update { it.copy(loading = false, source = null, crumbs = emptyList()) }; return }
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val src = c.actions.source(ref)
            val crumbs = c.actions.breadcrumb(ref)
            when (val r = c.actions.list(ref)) {
                is StorageResult.Ok -> {
                    val list = arrange(r.value, c.settings.current)
                    _state.update { s ->
                        val keys = if (s.selection.isEmpty()) emptySet() else r.value.map { it.ref.key() }.toSet()
                        s.copy(source = src, crumbs = crumbs, entries = r.value, shown = list, loading = false, error = null, selection = s.selection.filter { it in keys }.toSet())
                    }
                }
                is StorageResult.Failure -> failed(src, crumbs, r.code)
                is StorageResult.Unsupported -> failed(src, crumbs, ErrorCode.UNAVAILABLE)
            }
        }
    }

    private fun failed(src: Source?, crumbs: List<Pair<NodeRef, String>>, code: ErrorCode) = _state.update {
        it.copy(source = src, crumbs = crumbs, entries = emptyList(), shown = emptyList(), selection = emptySet(), anchor = null, loading = false, error = code)
    }

    /** Goes to the parent folder, or to the places list from a source root. Returns false when already at places. */
    fun up(): Boolean = up(record = true)

    /** Back falls through to the parent without recording, so repeated Back always ends at the places list. */
    private fun up(record: Boolean): Boolean {
        val s = _state.value
        if (s.location == null) return false
        val parent = s.crumbs.dropLast(1).lastOrNull()?.first
        go(parent, record)
        return true
    }

    private suspend fun arrange(list: List<Entry>, p: Prefs): List<Entry> = withContext(Dispatchers.Default) {
        sortEntries(list.filter { e -> !(e.isDirectory && TrashManager.isOwnFolder(e.name)) && (p.showHidden || !e.hidden) }, p)
    }

    fun toggle(e: Entry) = _state.update { s ->
        val k = e.ref.key()
        s.copy(selection = if (k in s.selection) s.selection - k else s.selection + k, anchor = k)
    }

    fun rangeTo(e: Entry, ordered: List<Entry>) = _state.update { s ->
        val a = ordered.indexOfFirst { it.ref.key() == s.anchor }
        val b = ordered.indexOfFirst { it.ref.key() == e.ref.key() }
        if (a < 0 || b < 0) s.copy(selection = s.selection + e.ref.key(), anchor = e.ref.key())
        else s.copy(selection = s.selection + ordered.subList(minOf(a, b), maxOf(a, b) + 1).map { it.ref.key() })
    }

    fun selectAll(ordered: List<Entry>) = _state.update { it.copy(selection = ordered.map { e -> e.ref.key() }.toSet()) }
    fun invert(ordered: List<Entry>) = _state.update { s -> s.copy(selection = ordered.map { it.ref.key() }.filter { it !in s.selection }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selection = emptySet(), anchor = null) }
    fun selected(): List<Entry> = _state.value.let { s -> s.shown.filter { it.ref.key() in s.selection } }

    companion object {
        const val MAX_HISTORY = 50
        fun sortEntries(list: List<Entry>, p: Prefs): List<Entry> {
            val byName = Comparator<Entry> { a, b -> NaturalOrder.compare(a.name, b.name) }
            var cmp: Comparator<Entry> = when (p.sortBy) {
                SortBy.NAME -> byName
                SortBy.SIZE -> compareBy<Entry, Long?>(nullsFirst()) { it.size }.then(byName)
                SortBy.DATE -> compareBy<Entry, Long?>(nullsFirst()) { it.modified }.then(byName)
                SortBy.TYPE -> compareBy<Entry> { FileNames.extension(it.name) ?: "" }.then(byName)
            }
            if (p.descending) cmp = cmp.reversed()
            if (p.foldersFirst) cmp = compareBy<Entry> { !it.isDirectory }.then(cmp)
            return list.sortedWith(cmp)
        }
    }
}
