package net.iegy.mofile.ops

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.storage.engine.RunResult
import net.iegy.mofile.ui.foldersChanged

/**
 * Serial queue of user-started operations. Execution happens in [FileOpsService] (dataSync foreground
 * service with a cancel action), started only from a visible screen, never at boot.
 */
class OpsController(private val app: Application, private val c: AppContainer) {
    private val queue = ArrayDeque<String>()
    private val _queued = MutableStateFlow<List<String>>(emptyList())
    val queued: StateFlow<List<String>> = _queued
    @Volatile var running: String? = null
        private set

    /** Started by a plain Paste, with no screen of its own: the person is told how it ended. */
    private val announced = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    @Synchronized
    fun submit(opId: String, announce: Boolean = false) {
        if (opId == running || opId in queue) return
        if (announce) announced += opId
        queue.addLast(opId)
        _queued.value = queue.toList()
        ContextCompat.startForegroundService(app, Intent(app, FileOpsService::class.java))
    }

    @Synchronized
    internal fun next(): String? {
        val id = queue.removeFirstOrNull()
        running = id
        _queued.value = queue.toList()
        return id
    }

    @Synchronized
    internal fun finished() { running = null }

    /** Cancel a running op at the next safe block, or drop a queued one without touching any file. */
    fun cancel(opId: String) {
        val wasQueued = synchronized(this) {
            val q = queue.remove(opId)
            _queued.value = queue.toList()
            q
        }
        if (wasQueued) c.scope.launch { markCancelled(opId) } else c.engine.cancel(opId)
    }

    fun cancelAll() {
        val ids = synchronized(this) { val l = queue.toList(); queue.clear(); _queued.value = emptyList(); l }
        ids.forEach { id -> c.scope.launch { markCancelled(id) } }
        running?.let { c.engine.cancel(it) }
    }

    private suspend fun markCancelled(opId: String) {
        val dao = c.db.operations()
        val now = System.currentTimeMillis()
        dao.items(opId).filter { it.state == ItemState.QUEUED.name }.forEach { dao.updateItem(it.copy(state = ItemState.CANCELLED.name, updatedAt = now)) }
        dao.get(opId)?.let { dao.updateOp(it.copy(state = BatchOutcome.CANCELLED.name, updatedAt = now)) }
    }

    /** Retry only failed/cancelled items; completed items are never repeated. */
    fun retry(opId: String) {
        c.scope.launch {
            if (c.engine.prepareRetry(opId) > 0) submit(opId)
        }
    }

    private suspend fun parentKey(key: String): String? {
        val ref = NodeRef.fromKey(key) ?: return null
        return c.sources.backend(ref.sourceId)?.ancestors(ref)?.getOrNull(1)?.key()
    }

    internal suspend fun onResult(r: RunResult) {
        c.basket.retarget(r.moved)
        val op = c.db.operations().get(r.opId) ?: return
        if (announced.remove(r.opId)) {
            val n = c.db.operations().items(r.opId).count { it.parentItemId == null && it.state == ItemState.DONE.name }
            c.ui.message.value = when (r.outcome) {
                BatchOutcome.DONE -> app.resources.getQuantityString(if (op.kind == OpKind.MOVE.name) net.iegy.mofile.R.plurals.pasted_moved else net.iegy.mofile.R.plurals.pasted_copied, n, n)
                BatchOutcome.CANCELLED -> app.getString(net.iegy.mofile.R.string.err_cancelled)
                else -> app.getString(net.iegy.mofile.R.string.paste_incomplete)
            }
        }
        val folders = LinkedHashSet<String>()
        if (op.kind == OpKind.MOVE.name) {
            // The index still knows where a moved item was, even for providers that can't say so once it's gone.
            val known = r.moved.map { it.oldKey }.chunked(500).flatMap { c.db.index().byKeys(it) }.associateBy { it.refKey }
            r.moved.mapNotNullTo(folders) { known[it.oldKey]?.parentKey ?: parentKey(it.oldKey) }
        }
        op.destKey?.let { folders += it }
        c.foldersChanged(folders.mapNotNull { NodeRef.fromKey(it) })
        // A partial folder move also took some files from deeper inside.
        if (op.kind == OpKind.MOVE.name && r.outcome != BatchOutcome.DONE) {
            c.db.operations().items(r.opId).mapNotNull { NodeRef.fromKey(it.srcKey)?.sourceId }.distinct()
                .forEach { c.indexer.scan(it, force = true) }
        }
    }
}
