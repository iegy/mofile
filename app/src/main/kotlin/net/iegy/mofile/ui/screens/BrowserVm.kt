package net.iegy.mofile.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.iegy.mofile.MoFileApp
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.naming.NaturalOrder
import net.iegy.mofile.data.Prefs
import net.iegy.mofile.data.SortBy
import net.iegy.mofile.storage.engine.TrashManager

data class BrowserState(
    val location: NodeRef? = null,
    val source: Source? = null,
    val entries: List<Entry> = emptyList(),
    val loading: Boolean = false,
    val error: ErrorCode? = null,
    val crumbs: List<Pair<NodeRef, String>> = emptyList(),
    val selection: Set<String> = emptySet(),
    val anchor: String? = null,
)

/** One browser pane (two exist on wide screens). Keeps location, selection and scroll per folder. */
class BrowserVm(app: Application) : AndroidViewModel(app) {
    val c = (app as MoFileApp).container
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()
    private val scroll = HashMap<String, Pair<Int, Int>>()
    private var loadJob: Job? = null

    fun savedScroll(ref: NodeRef?): Pair<Int, Int> = scroll[ref?.key() ?: "places"] ?: (0 to 0)
    fun saveScroll(ref: NodeRef?, index: Int, offset: Int) { scroll[ref?.key() ?: "places"] = index to offset }

    fun open(ref: NodeRef?) {
        _state.update { it.copy(location = ref, selection = emptySet(), anchor = null, error = null, entries = if (it.location == ref) it.entries else emptyList()) }
        reload()
    }

    fun reload() {
        val ref = _state.value.location ?: run { _state.update { it.copy(loading = false, source = null, crumbs = emptyList()) }; return }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val src = c.actions.source(ref)
            val crumbs = c.actions.breadcrumb(ref)
            when (val r = c.actions.list(ref)) {
                is StorageResult.Ok -> _state.update { s ->
                    val keys = r.value.map { it.ref.key() }.toSet()
                    s.copy(source = src, crumbs = crumbs, entries = r.value, loading = false, error = null, selection = s.selection.filter { it in keys }.toSet())
                }
                is StorageResult.Failure -> _state.update { it.copy(source = src, crumbs = crumbs, entries = emptyList(), loading = false, error = r.code) }
                is StorageResult.Unsupported -> _state.update { it.copy(source = src, crumbs = crumbs, entries = emptyList(), loading = false, error = ErrorCode.UNAVAILABLE) }
            }
        }
    }

    /** Goes to the parent folder, or to the places list from a source root. Returns false when already at places. */
    fun up(): Boolean {
        val s = _state.value
        if (s.location == null) return false
        val parent = s.crumbs.dropLast(1).lastOrNull()?.first
        open(parent)
        return true
    }

    fun visible(p: Prefs): List<Entry> = sortEntries(
        _state.value.entries.filter { e -> !(e.isDirectory && e.name == TrashManager.TRASH_DIR) && (p.showHidden || !e.hidden) },
        p,
    )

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
    fun selected(p: Prefs): List<Entry> = visible(p).filter { it.ref.key() in _state.value.selection }

    companion object {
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
