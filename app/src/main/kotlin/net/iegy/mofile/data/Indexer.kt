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

    private suspend fun runScan(sourceId: String) {
        val s = sources.get(sourceId) ?: return
        if (sources.checkAccess(s) != AccessState.GRANTED) return
        val b = sources.backend(s)
        val gen = kotlin.random.Random.nextLong()
        val queue = ArrayDeque<Pair<NodeRef, String>>()
        queue.add(s.rootRef to "")
        val visited = hashSetOf(s.rootRef)
        var scanned = 0
        // A folder Android keeps closed (Android/data on recent versions) must not stop old rows from being cleaned,
        // or deleted files would stay in Home, search and large files forever, and the scan would never count as complete.
        // Only an unreadable root or a cut-short walk keeps old rows and marks the index incomplete.
        var truncated = false
        var rootListed = false
        val batch = ArrayList<IndexedEntryEntity>(BATCH)
        while (queue.isNotEmpty() && coroutineContext.isActive) {
            val (dir, prefix) = queue.removeFirst()
            val children = (b.list(dir) as? StorageResult.Ok)?.value
            if (children == null) continue
            if (dir == s.rootRef) rootListed = true
            for (c in children) {
                coroutineContext.ensureActive()
                if (c.isDirectory && (c.name == TrashManager.TRASH_DIR || !visited.add(c.ref))) continue
                val path = if (prefix.isEmpty()) c.name else "$prefix/${c.name}"
                batch += row(c, path, gen)
                scanned++
                if (c.isDirectory) queue.add(c.ref to path)
                // Fewer, bigger writes: every write makes the open screens that watch the index query it again.
                if (batch.size >= BATCH) {
                    write(sourceId) { db.index().upsert(batch) }
                    batch.clear()
                    publish(sourceId, IndexState(true, scanned, _state.value[sourceId]?.finishedAt, false))
                }
                if (scanned >= maxEntries) { truncated = true; queue.clear(); break }
            }
        }
        coroutineContext.ensureActive()
        val complete = rootListed && !truncated
        write(sourceId) {
            if (batch.isNotEmpty()) db.index().upsert(batch)
            if (complete) db.index().deleteStale(sourceId, gen)
        }
        publish(sourceId, IndexState(false, scanned, System.currentTimeMillis(), complete))
    }

    /** Apply file changes immediately. New or renamed folders also need a recursive scan. */
    suspend fun refreshFolder(dir: NodeRef) = withContext(Dispatchers.IO) {
        val s = sources.get(dir.sourceId) ?: return@withContext
        if (s.accessState != AccessState.GRANTED) return@withContext
        val active = jobs[s.id]?.takeIf { it.isActive }
        active?.cancelAndJoin()
        var rescan = active != null
        lock(s.id).withLock {
            val parentPath = if (dir == s.rootRef) "" else db.index().one(dir.key())?.path
            val children = (sources.backend(s).list(dir) as? StorageResult.Ok)?.value
            if (children == null || parentPath == null) {
                rescan = true
                return@withLock
            }
            val gen = System.currentTimeMillis()
            val rows = children.filterNot { it.isDirectory && it.name == TrashManager.TRASH_DIR }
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
                if (rows.any { it.isDir && before[it.refKey]?.path != it.path }) rescan = true
                index.upsert(rows)
            }
            _state.update { states ->
                val prev = states[s.id] ?: IndexState(false, 0, null, false)
                states + (s.id to prev.copy(finishedAt = gen))
            }
        }
        if (rescan) scan(s.id, force = true)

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
