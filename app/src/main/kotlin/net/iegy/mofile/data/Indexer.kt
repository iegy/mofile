package net.iegy.mofile.data

import androidx.room.withTransaction
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.search.ArabicNormalizer
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.storage.engine.TrashManager
import net.iegy.mofile.storage.repo.SourceRepository

data class IndexState(val running: Boolean, val scanned: Int, val finishedAt: Long?, val complete: Boolean)

/**
 * Local name index per granted source (names, sizes, dates and display paths only, no content).
 * Home, Search and Space can request scans. Nothing runs at boot.
 */
class Indexer(
    private val db: MoFileDatabase,
    private val sources: SourceRepository,
    private val scope: CoroutineScope,
    private val maxEntries: Int = 300_000,
) {
    private val _state = MutableStateFlow<Map<String, IndexState>>(emptyMap())
    val state: StateFlow<Map<String, IndexState>> = _state.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lock(id: String) = locks.computeIfAbsent(id) { Mutex() }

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
        val active = jobs[sourceId]
        if (active?.isActive == true) {
            if (!force) return
            active.cancel()
        }
        val st = _state.value[sourceId]
        if (!force && st?.complete == true && st.finishedAt != null && System.currentTimeMillis() - st.finishedAt < 10 * 60_000L) return
        jobs[sourceId] = scope.launch(scanDispatcher) {
            lock(sourceId).withLock {
                publish(sourceId, IndexState(true, 0, st?.finishedAt, false))
                try {
                    runScan(sourceId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("MoFile", "Index scan failed: " + e.javaClass.simpleName)
                } finally {
                    val last = _state.value[sourceId]
                    if (last?.running == true) publish(sourceId, last.copy(running = false, complete = false))
                }
            }
        }
    }

    private val launched = HashSet<String>()

    /** The home screen keeps its numbers fresh: one low-priority rescan per place per app start, never more. */
    @Synchronized
    fun scanOncePerLaunch(sourceId: String) { if (launched.add(sourceId)) scan(sourceId) }

    fun scanAll(force: Boolean = false) {
        scope.launch { sources.all().filter { it.accessState == AccessState.GRANTED }.forEach { scan(it.id, force) } }
    }

    @Synchronized
    fun cancel(sourceId: String) {
        launched.remove(sourceId)
        jobs[sourceId]?.cancel()
        _state.update { it - sourceId }
    }

    private fun publish(id: String, s: IndexState) { _state.update { it + (id to s) } }

    // A grant can disappear during a provider read. Serialize the check with the write
    // so no suspended scan can recreate rows after revocation/removal wipes them.
    private suspend fun write(id: String, block: suspend () -> Unit) = db.withTransaction {
        if (db.sources().get(id)?.accessState != AccessState.GRANTED.name) throw CancellationException()
        block()
    }

    private class Walk(val scanned: Int, val rootListed: Boolean, val truncated: Boolean)

    /**
     * Stores everything under [start], whose own path is [prefix]. A folder Android keeps closed (Android/data on recent
     * versions) is skipped: it must not stop old rows from being cleaned, or deleted files would stay in Home and search.
     */
    private suspend fun walk(id: String, b: StorageBackend, start: NodeRef, prefix: String, gen: Long, onProgress: (Int) -> Unit = {}): Walk {
        val queue = ArrayDeque<Pair<NodeRef, String>>()
        queue.add(start to prefix)
        val visited = hashSetOf(start)
        var scanned = 0
        var truncated = false
        var rootListed = false
        val batch = ArrayList<IndexedEntryEntity>(BATCH)
        while (queue.isNotEmpty()) {
            coroutineContext.ensureActive()
            val (dir, parent) = queue.removeFirst()
            val children = (b.list(dir) as? StorageResult.Ok)?.value ?: continue
            if (dir == start) rootListed = true
            for (c in children) {
                coroutineContext.ensureActive()
                if (c.isDirectory && (TrashManager.isOwnFolder(c.name) || !visited.add(c.ref))) continue
                val path = if (parent.isEmpty()) c.name else "$parent/${c.name}"
                batch += row(c, path, gen)
                scanned++
                if (c.isDirectory) queue.add(c.ref to path)
                // Fewer, bigger writes: every write makes the open screens that watch the index query it again.
                if (batch.size >= BATCH) {
                    write(id) { db.index().upsert(batch) }
                    batch.clear()
                    onProgress(scanned)
                }
                if (scanned >= maxEntries) { truncated = true; queue.clear(); break }
            }
        }
        coroutineContext.ensureActive()
        if (batch.isNotEmpty()) write(id) { db.index().upsert(batch) }
        return Walk(scanned, rootListed, truncated)
    }

    private suspend fun runScan(sourceId: String) {
        val s = sources.get(sourceId) ?: return
        if (sources.checkAccess(s) != AccessState.GRANTED) return
        val gen = kotlin.random.Random.nextLong()
        val w = walk(sourceId, sources.backend(s), s.rootRef, "", gen) { n ->
            publish(sourceId, IndexState(true, n, _state.value[sourceId]?.finishedAt, false))
        }
        // Only an unreadable root or a cut-short walk keeps old rows and marks the index incomplete.
        val complete = w.rootListed && !w.truncated
        if (complete) write(sourceId) { db.index().deleteStale(sourceId, gen) }
        publish(sourceId, IndexState(false, w.scanned, System.currentTimeMillis(), complete))
    }

    /** Applies a change made in MoFile at once, with everything inside folders that came, went or were renamed. */
    suspend fun refreshFolder(dir: NodeRef) = withContext(Dispatchers.IO) {
        val s = sources.get(dir.sourceId) ?: return@withContext
        if (s.accessState != AccessState.GRANTED) return@withContext
        val active = jobs[s.id]?.takeIf { it.isActive }
        active?.cancelAndJoin()
        var rescan = active != null
        val b = sources.backend(s)
        var came = emptyList<IndexedEntryEntity>()
        val gen = kotlin.random.Random.nextLong()
        lock(s.id).withLock {
            val parentPath = if (dir == s.rootRef) "" else db.index().one(dir.key())?.path
            val children = (b.list(dir) as? StorageResult.Ok)?.value
            if (children == null || parentPath == null) {
                rescan = true
                return@withLock
            }
            val rows = children.filterNot { it.isDirectory && TrashManager.isOwnFolder(it.name) }
                .map { row(it, if (parentPath.isEmpty()) it.name else "$parentPath/${it.name}", gen) }
            write(s.id) {
                val index = db.index()
                val before = index.children(dir.key()).associateBy { it.refKey }
                val present = rows.associateBy { it.refKey }
                for ((key, old) in before) {
                    val new = present[key]
                    if (old.isDir && (new?.isDir != true || new.path != old.path)) index.deleteTree(key)
                    else if (new == null) index.deleteOne(key)
                }
                came = rows.filter { it.isDir && before[it.refKey]?.path != it.path }
                index.upsert(rows)
            }
            _state.update { states ->
                val prev = states[s.id] ?: IndexState(false, 0, null, false)
                states + (s.id to prev.copy(finishedAt = System.currentTimeMillis()))
            }
        }
        if (rescan) scan(s.id, force = true)
        // Read only the folders that are new, not the whole phone again.
        else if (came.isNotEmpty()) scope.launch(scanDispatcher) {
            lock(s.id).withLock { for (r in came) NodeRef.fromKey(r.refKey)?.let { walk(s.id, b, it, r.path, gen) } }
            _state.update { st -> st[s.id]?.let { st + (s.id to it.copy(finishedAt = System.currentTimeMillis())) } ?: st }
        }

        // Changes through a picked folder also invalidate an overlapping volume, and vice versa.
        val path = Identity.physicalPath(s, dir)
        for (other in sources.all()) {
            if (other.id == s.id || other.accessState != AccessState.GRANTED) continue
            val root = Identity.physicalPath(other, other.rootRef)
            if (path != null && root != null && (Identity.isWithin(path, root) || Identity.isWithin(root, path))) {
                scan(other.id, force = true)
            }
        }
    }

    private companion object { const val BATCH = 3000 }
}
