package net.iegy.mofile.ops

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.storage.engine.RunResult

/**
 * Serial queue of user-started operations. Execution happens in [FileOpsService] (dataSync foreground
 * service with a cancel action), started only from a visible screen, never at boot.
 */
class OpsController(private val app: Application, private val c: AppContainer) {
    private val queue = ArrayDeque<String>()
    private val _queued = MutableStateFlow<List<String>>(emptyList())
    val queued: StateFlow<List<String>> = _queued
    private val _results = MutableSharedFlow<RunResult>(extraBufferCapacity = 8)
    val results: SharedFlow<RunResult> = _results
    @Volatile var running: String? = null
        private set

    @Synchronized
    fun submit(opId: String) {
        if (opId == running || opId in queue) return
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

    internal suspend fun onResult(r: RunResult) {
        c.basket.retarget(r.moved)
        val op = c.db.operations().get(r.opId)
        val dest = op?.destKey?.let { NodeRef.fromKey(it) }
        if (op?.kind == OpKind.MOVE.name) {
            // A partial folder transfer can also have moved some children.
            val items = c.db.operations().items(r.opId)
            val moved = items.filter { it.state == ItemState.DONE.name && it.parentItemId == null }.map { it.srcKey }
            val oldRows = moved.chunked(500).flatMap { c.db.index().byKeys(it) }
            for (key in oldRows.mapNotNull { it.parentKey }.distinct()) {
                val parent = NodeRef.fromKey(key) ?: continue
                runCatching { c.indexer.refreshFolder(parent) }
            }
            // Also catch an in-flight walk that had not indexed the old parent yet.
            if (oldRows.size != moved.size || r.outcome != BatchOutcome.DONE) {
                items.mapNotNull { NodeRef.fromKey(it.srcKey)?.sourceId }.distinct()
                    .forEach { c.indexer.scan(it, force = true) }
            }
        }
        if (dest != null) {
            runCatching { c.indexer.refreshFolder(dest) }
            c.ui.folderChanged(dest)
        }
        if (r.moved.isNotEmpty()) c.ui.transfers.value = System.nanoTime()
        _results.tryEmit(r)
    }
}
