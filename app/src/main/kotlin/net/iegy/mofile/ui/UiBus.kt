package net.iegy.mofile.ui

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.Category

enum class DestMode { COPY, MOVE, RESTORE, ZIP_CREATE, EXTRACT, VAULT_OUT }

/** What the destination picker is choosing a folder for. */
data class DestRequest(
    val mode: DestMode,
    val refs: List<NodeRef> = emptyList(),
    val fromBasket: Boolean = false,
    val trashRecordId: String? = null,
    val zipSource: Entry? = null,
    val zipEntries: List<String> = emptyList(),
    val zipName: String? = null,
    val vaultIds: List<String> = emptyList(),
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
    /** The list [viewer] was opened from, in its order, for swiping to the next picture or song. */
    val viewerList = MutableStateFlow<List<Entry>>(emptyList())
    /** Open the viewer on the file's properties. */
    val viewerInfo = MutableStateFlow(false)
    /** Where each video or sound stopped, until the app is closed. */
    val resume = HashMap<String, Long>()
    /** Text file open in the editor. */
    val editor = MutableStateFlow<Entry?>(null)
    val dest = MutableStateFlow<DestRequest?>(null)
    /** Files picked up by Copy or Cut. */
    val clip = MutableStateFlow<Clip?>(null)
    /** Password typed for the open archive, and whether it turned out wrong. In memory only. */
    val zipPassword = MutableStateFlow<String?>(null)
    val zipPasswordWrong = MutableStateFlow(false)
    /** Files on their way into the vault, waiting for it to be opened. */
    val vaultPending = MutableStateFlow<List<Entry>>(emptyList())
    /** Selection handed to batch tools (rename, zip). */
    val toolRefs = MutableStateFlow<List<Entry>>(emptyList())
    /** Archive opened in the zip browser. */
    val zip = MutableStateFlow<Entry?>(null)
    /** Search text to prefill. */
    val searchText = MutableStateFlow<String?>(null)
    /** Home category to list in full: exactly the files of that kind. */
    val searchCategory = MutableStateFlow<Category?>(null)
    /** One-shot message shown by the root snackbar host. */
    val message = MutableStateFlow<String?>(null)

    /** true while the browser is in selection mode: the bottom navigation is replaced by selection actions. */
    val selecting = MutableStateFlow(false)

    /** Keys of folders whose contents changed; open panes showing one of them reload. */
    val changed = MutableSharedFlow<Set<String>>(extraBufferCapacity = 64)
    fun folderChanged(vararg refs: NodeRef) { changed.tryEmit(refs.map { it.key() }.toSet()) }

    /** Set when a search result opened the browser: Back returns to the results instead of walking up. */
    val returnToSearch = MutableStateFlow(false)
}
