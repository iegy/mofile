package net.iegy.mofile.ui

import kotlinx.coroutines.flow.MutableStateFlow
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef

enum class DestMode { COPY, MOVE, RESTORE, ZIP_CREATE, EXTRACT }

/** What the destination picker is choosing a folder for. */
data class DestRequest(
    val mode: DestMode,
    val refs: List<NodeRef> = emptyList(),
    val fromBasket: Boolean = false,
    val trashRecordId: String? = null,
    val zipSource: Entry? = null,
    val zipEntries: List<String> = emptyList(),
    val zipName: String? = null,
    /** Two-pane copy/move: the other pane's folder, shown straight in the review step. */
    val presetDest: NodeRef? = null,
)

/** Small in-memory hand-offs between screens (kept out of navigation routes). */
/** Snackbar with an action (e.g. undo trash). The action runs in the app scope. */
class UndoRequest(val message: String, val actionLabel: String, val action: suspend () -> Unit)

class UiBus {
    val undo = MutableStateFlow<UndoRequest?>(null)

    /** A folder to open in the browser (from search, home, space, operations). */
    val openLocation = MutableStateFlow<NodeRef?>(null)
    /** Item to highlight after opening its location. */
    val highlight = MutableStateFlow<String?>(null)
    val viewer = MutableStateFlow<Entry?>(null)
    /** Text file open in the editor. */
    val editor = MutableStateFlow<Entry?>(null)
    val dest = MutableStateFlow<DestRequest?>(null)
    /** Selection handed to batch tools (rename, zip). */
    val toolRefs = MutableStateFlow<List<Entry>>(emptyList())
    /** Archive opened in the zip browser. */
    val zip = MutableStateFlow<Entry?>(null)
    /** Search text to prefill (home categories, saved filters). */
    val searchText = MutableStateFlow<String?>(null)
    /** One-shot message shown by the root snackbar host. */
    val message = MutableStateFlow<String?>(null)

    /** true while the browser is in selection mode: the bottom navigation is replaced by selection actions. */
    val selecting = MutableStateFlow(false)

    /** A folder whose contents changed from work that outlives the screen (key, time); open panes showing it reload. */
    val transfers = MutableStateFlow(0L)
    val changed = MutableStateFlow<Pair<String, Long>?>(null)
    fun folderChanged(ref: NodeRef) { changed.value = ref.key() to System.nanoTime() }

    /** Set when a search result opened the browser: Back returns to the results instead of walking up. */
    val returnToSearch = MutableStateFlow(false)
}
