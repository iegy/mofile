package net.iegy.mofile.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.search.ArabicNormalizer
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.TrashManager
import net.iegy.mofile.storage.repo.SourceRepository
import kotlin.coroutines.coroutineContext

data class IndexState(val running: Boolean, val scanned: Int, val finishedAt: Long?, val complete: Boolean)

/**
 * Local name index per granted source (names, sizes, dates and display paths only, no content).
 * Scans run only when the user opens search/space or asks for it; nothing runs at boot.
 */
class Indexer(
    private val db: MoFileDatabase,
    private val sources: SourceRepository,
    private val scope: CoroutineScope,
    private val maxEntries: Int = 300_000,
) {
    private val _state = MutableStateFlow<Map<String, IndexState>>(emptyMap())
    val state: StateFlow<Map<String, IndexState>> = _state.asStateFlow()
    private val jobs = HashMap<String, Job>()

    /**
     * Scans run on one low-priority thread: a whole-device scan on a real phone touches hundreds of thousands of
     * files and must never compete with the screen or with the person's own file work.
     */
    private val scanDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "mofile-index")
    }.asCoroutineDispatcher()

    fun row(e: Entry, path: String, generation: Long) = IndexedEntryEntity(
        refKey = e.ref.key(), sourceId = e.ref.sourceId, parentKey = e.parent?.key(), originalName = e.name,
        searchKey = ArabicNormalizer.normalize(e.name), mime = e.mime, size = e.size, modified = e.modified,
        isDir = e.isDirectory, path = path, generation = generation,
    )

    @Synchronized
    fun scan(sourceId: String, force: Boolean = false) {
        if (jobs[sourceId]?.isActive == true) return
        val st = _state.value[sourceId]
        if (!force && st?.complete == true && st.finishedAt != null && System.currentTimeMillis() - st.finishedAt < 10 * 60_000L) return
        jobs[sourceId] = scope.launch(scanDispatcher) { runScan(sourceId) }
    }

    private val launched = HashSet<String>()

    /** The home screen keeps its numbers fresh: one low-priority rescan per place per app start, never more. */
    @Synchronized
    fun scanOncePerLaunch(sourceId: String) { if (launched.add(sourceId)) scan(sourceId) }

    fun scanAll(force: Boolean = false) {
        scope.launch { sources.all().filter { it.accessState == AccessState.GRANTED }.forEach { scan(it.id, force) } }
    }

    fun cancel(sourceId: String) { jobs[sourceId]?.cancel() }

    private fun publish(id: String, s: IndexState) { _state.value = _state.value + (id to s) }

    private suspend fun runScan(sourceId: String) {
        val s = sources.get(sourceId) ?: return
        if (sources.checkAccess(s) != AccessState.GRANTED) return
        val b = sources.backend(s)
        val gen = System.currentTimeMillis()
        val queue = ArrayDeque<Pair<NodeRef, String>>()
        queue.add(s.rootRef to "")
        var scanned = 0
        // A folder Android keeps closed (Android/data on recent versions) must not stop old rows from being cleaned,
        // or deleted files would stay in Home, search and large files forever, and the scan would never count as complete.
        // Only an unreadable root or a cut-short walk keeps old rows and marks the index incomplete.
        var truncated = false
        var rootListed = false
        val batch = ArrayList<IndexedEntryEntity>(BATCH)
        publish(sourceId, IndexState(true, 0, _state.value[sourceId]?.finishedAt, false))
        while (queue.isNotEmpty() && coroutineContext.isActive) {
            val (dir, prefix) = queue.removeFirst()
            val children = (b.list(dir) as? StorageResult.Ok)?.value
            if (children == null) continue
            if (dir == s.rootRef) rootListed = true
            for (c in children) {
                if (c.isDirectory && c.name == TrashManager.TRASH_DIR) continue
                val path = if (prefix.isEmpty()) c.name else "$prefix/${c.name}"
                batch += row(c, path, gen)
                scanned++
                if (c.isDirectory) queue.add(c.ref to path)
                // Fewer, bigger writes: every write makes the open screens that watch the index query it again.
                if (batch.size >= BATCH) {
                    db.index().upsert(batch.toList()); batch.clear()
                    publish(sourceId, IndexState(true, scanned, _state.value[sourceId]?.finishedAt, false))
                }
                if (scanned >= maxEntries) { truncated = true; queue.clear(); break }
            }
        }
        if (batch.isNotEmpty()) db.index().upsert(batch)
        val finished = coroutineContext.isActive
        if (finished && rootListed && !truncated) db.index().deleteStale(sourceId, gen)
        publish(sourceId, IndexState(false, scanned, if (finished) System.currentTimeMillis() else _state.value[sourceId]?.finishedAt, finished && rootListed && !truncated))
    }

    /** Incremental refresh of one folder's direct children after a change made in MoFile. */
    suspend fun refreshFolder(dir: NodeRef) = withContext(Dispatchers.IO) {
        val s = sources.get(dir.sourceId) ?: return@withContext
        if (s.accessState != AccessState.GRANTED) return@withContext
        val b = sources.backend(s)
        val children = (b.list(dir) as? StorageResult.Ok)?.value ?: return@withContext
        val parentPath = if (dir.id == s.rootId) "" else db.index().one(dir.key())?.path ?: return@withContext
        val gen = System.currentTimeMillis()
        val rows = children.filter { !(it.isDirectory && it.name == TrashManager.TRASH_DIR) }
            .map { row(it, if (parentPath.isEmpty()) it.name else "$parentPath/${it.name}", gen) }
        db.index().upsert(rows)
        val present = rows.map { it.refKey }.toSet()
        db.index().childKeys(dir.key()).filter { it !in present }.forEach { db.index().deleteOne(it) }
    }

    private companion object { const val BATCH = 3000 }
}
