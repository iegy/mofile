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
import net.iegy.mofile.core.backend.StorageBackend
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

    private class Walk(val scanned: Int, val rootListed: Boolean, val truncated: Boolean)

    /** Stores everything under [start], whose own path is [prefix]. A folder Android keeps closed is skipped. */
    private suspend fun walk(b: StorageBackend, start: NodeRef, prefix: String, gen: Long, onProgress: (Int) -> Unit = {}): Walk {
        val queue = ArrayDeque<Pair<NodeRef, String>>()
        queue.add(start to prefix)
        var scanned = 0
        var truncated = false
        var rootListed = false
        val batch = ArrayList<IndexedEntryEntity>(BATCH)
        while (queue.isNotEmpty() && coroutineContext.isActive) {
            val (dir, parent) = queue.removeFirst()
            val children = (b.list(dir) as? StorageResult.Ok)?.value ?: continue
            if (dir == start) rootListed = true
            for (c in children) {
                if (c.isDirectory && c.name == TrashManager.TRASH_DIR) continue
                val path = if (parent.isEmpty()) c.name else "$parent/${c.name}"
                batch += row(c, path, gen)
                scanned++
                if (c.isDirectory) queue.add(c.ref to path)
                // Fewer, bigger writes: every write makes the open screens that watch the index query it again.
                if (batch.size >= BATCH) { db.index().upsert(batch.toList()); batch.clear(); onProgress(scanned) }
                if (scanned >= maxEntries) { truncated = true; queue.clear(); break }
            }
        }
        if (batch.isNotEmpty()) db.index().upsert(batch)
        return Walk(scanned, rootListed, truncated)
    }

    private suspend fun runScan(sourceId: String) {
        val s = sources.get(sourceId) ?: return
        if (sources.checkAccess(s) != AccessState.GRANTED) return
        val gen = System.currentTimeMillis()
        publish(sourceId, IndexState(true, 0, _state.value[sourceId]?.finishedAt, false))
        val w = walk(sources.backend(s), s.rootRef, "", gen) { n -> publish(sourceId, IndexState(true, n, _state.value[sourceId]?.finishedAt, false)) }
        val finished = coroutineContext.isActive
        // Only an unreadable root or a cut-short walk keeps old rows and marks the index incomplete. A closed folder inside
        // (Android/data on recent versions) must not: deleted files would then stay in Home, search and large files forever.
        val complete = finished && w.rootListed && !w.truncated
        if (complete) db.index().deleteStale(sourceId, gen)
        publish(sourceId, IndexState(false, w.scanned, if (finished) System.currentTimeMillis() else _state.value[sourceId]?.finishedAt, complete))
    }

    /** Brings one folder up to date after a change made in MoFile, with everything inside folders that came or went. */
    suspend fun refreshFolder(dir: NodeRef) = withContext(Dispatchers.IO) {
        val s = sources.get(dir.sourceId) ?: return@withContext
        if (s.accessState != AccessState.GRANTED) return@withContext
        val b = sources.backend(s)
        val children = (b.list(dir) as? StorageResult.Ok)?.value ?: return@withContext
        val parentPath = if (dir.id == s.rootId) "" else db.index().one(dir.key())?.path ?: return@withContext
        val gen = System.currentTimeMillis()
        val rows = children.filter { !(it.isDirectory && it.name == TrashManager.TRASH_DIR) }
            .map { row(it, if (parentPath.isEmpty()) it.name else "$parentPath/${it.name}", gen) }
        val before = db.index().childKeys(dir.key()).toSet()
        db.index().upsert(rows)
        for (gone in before - rows.map { it.refKey }.toSet()) {
            db.index().one(gone)?.takeIf { it.isDir }?.let { db.index().deleteUnder(s.id, it.path) }
            db.index().deleteOne(gone)
        }
        val came = rows.filter { it.isDir && it.refKey !in before }
        if (came.isNotEmpty()) scope.launch(scanDispatcher) {
            for (r in came) NodeRef.fromKey(r.refKey)?.let { walk(b, it, r.path, gen) }
        }
    }

    private companion object { const val BATCH = 3000 }
}
