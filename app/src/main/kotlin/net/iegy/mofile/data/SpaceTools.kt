package net.iegy.mofile.data

import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.analysis.ScanFile
import net.iegy.mofile.core.analysis.SpaceAnalysis
import net.iegy.mofile.core.analysis.SpaceReport
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.dup.DupCandidate
import net.iegy.mofile.core.dup.DupGroup
import net.iegy.mofile.core.dup.DuplicateFinder
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.util.Hashing
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.storage.repo.SourceRepository

/** What a space report covered: which places, how many indexed files, when. Shown next to every number. */
data class SpaceView(
    val report: SpaceReport,
    val sources: List<Source>,
    /** "/<sourceId>/<dir path>" → refKey of that folder, so a folder row can be opened. */
    val folderKeys: Map<String, String>,
    val rows: Map<String, IndexedEntryEntity>,
    val createdAt: Long,
) {
    fun label(path: String): String {
        val trimmed = path.trimStart('/')
        val id = trimmed.substringBefore('/')
        val rest = trimmed.substringAfter('/', "")
        val l = sources.firstOrNull { it.id == id }?.label ?: id
        return if (rest.isEmpty()) l else "$l/$rest"
    }
}

data class DupProgress(val running: Boolean, val hashed: Int, val candidates: Int, val done: Boolean)

/**
 * Space analysis over the local index, and confirmed duplicates
 * (same size → 64 KB sample to rule out → full SHA-256 → byte-by-byte compare). Nothing here deletes.
 */
class SpaceTools(private val db: MoFileDatabase, private val sources: SourceRepository) {
    private val _dup = MutableStateFlow(DupProgress(false, 0, 0, false))
    val dupProgress: StateFlow<DupProgress> = _dup.asStateFlow()

    /** Full hashes kept for the session, keyed by ref+size+modified, so a cancelled scan resumes where it stopped. */
    private val hashCache = object : android.util.LruCache<String, String>(2048) {}
    private val known = ConcurrentHashMap<String, Source>()

    suspend fun report(sourceIds: List<String>, oldDays: Int, largeMb: Int): SpaceView = withContext(Dispatchers.IO) {
        val srcs = Identity.coverage(sourceIds.mapNotNull { sources.get(it) })
        srcs.forEach { known[it.id] = it }
        val ctx = currentCoroutineContext()
        val folderKeys = HashMap<String, String>()
        val rep = db.index().reportCursor(srcs.map { it.id }).use { cur ->
            val files = sequence {
                while (cur.moveToNext()) {
                    ctx.ensureActive()
                    val key = cur.getString(0)
                    val id = cur.getString(1)
                    val path = cur.getString(2).trim('/')
                    if (cur.getInt(6) != 0) {
                        folderKeys["/$id/$path"] = key
                        continue
                    }
                    val dir = path.substringBeforeLast('/', "")
                    yield(ScanFile(key, if (dir.isEmpty()) "/$id" else "/$id/$dir", cur.getString(3),
                        if (cur.isNull(4)) null else cur.getLong(4), if (cur.isNull(5)) null else cur.getLong(5)))
                }
            }
            SpaceAnalysis.report(files.asIterable(), System.currentTimeMillis(), oldDays, largeMb * 1_000_000L)
        }
        val visible = (rep.largestFiles + rep.oldDownloads).map { it.key }.distinct()
        val rows = db.index().byKeys(visible).associateBy { it.refKey }
        val folders = rep.largestFolders.mapNotNull { f -> folderKeys[f.path]?.let { f.path to it } }.toMap()
        SpaceView(rep, srcs, folders, rows, System.currentTimeMillis())
    }

    /** Read only repeated sizes and hash one size group at a time. */
    suspend fun duplicates(view: SpaceView, minBytes: Long = 1): List<DupGroup> = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val byId = view.sources.associateBy { it.id }
        _dup.value = DupProgress(true, 0, 0, false)
        var hashed = 0
        val groups = ArrayList<DupGroup>()
        try {
            db.index().duplicateCursor(byId.keys.toList(), minBytes).use { cur ->
                val total = cur.count
                _dup.value = DupProgress(true, 0, total, false)
                val candidates = ArrayList<DupCandidate>()
                val modified = HashMap<String, Long>()
                val finder = DuplicateFinder(
                    sampleHash = { c -> ctx.ensureActive(); read(c.key) { sample(it) } },
                    fullHash = { c ->
                        ctx.ensureActive()
                        val cacheKey = modified[c.key]?.let { "${c.key}|${c.size}|$it" }
                        val hash = cacheKey?.let { hashCache.get(it) }
                            ?: read(c.key) { Hashing.sha256(it) { !ctx.isActive } }?.also {
                                if (cacheKey != null) hashCache.put(cacheKey, it)
                            }
                        _dup.value = DupProgress(true, ++hashed, total, false)
                        hash
                    },
                    bytesEqual = { a, b -> ctx.ensureActive(); bytesEqual(a.key, b.key) { !ctx.isActive } },
                    isCancelled = { !ctx.isActive },
                )
                fun flush() {
                    groups += finder.find(candidates)
                    candidates.clear()
                    modified.clear()
                }
                while (cur.moveToNext()) {
                    ctx.ensureActive()
                    val size = cur.getLong(1)
                    if (candidates.isNotEmpty() && size != candidates.first().size) flush()
                    val key = cur.getString(0)
                    val ref = NodeRef.fromKey(key) ?: continue
                    val s = byId[ref.sourceId] ?: continue
                    if (!cur.isNull(2)) modified[key] = cur.getLong(2)
                    candidates += DupCandidate(key, Identity.identityKey(s, ref), size)
                }
                flush()
                ctx.ensureActive()
                _dup.value = DupProgress(false, hashed, total, true)
            }
            groups.sortedByDescending { it.potentialSavings }
        } finally {
            if (_dup.value.running) _dup.value = _dup.value.copy(running = false)
        }
    }

    /** Re-check at execution time: every listed file must still hash the same as the one kept. Bypasses the cache. */
    suspend fun stillIdentical(keepKey: String, others: List<String>): Boolean = withContext(Dispatchers.IO) {
        val distinct = HashSet<String>()
        for (key in others + keepKey) {
            val ref = NodeRef.fromKey(key) ?: return@withContext false
            val source = sources.get(ref.sourceId) ?: return@withContext false
            if (sources.checkAccess(source) != AccessState.GRANTED || !distinct.add(Identity.identityKey(source, ref))) {
                return@withContext false
            }
            known[source.id] = source
        }
        val h = read(keepKey) { full(it) } ?: return@withContext false
        others.all { k -> read(k) { full(it) } == h && bytesEqual(keepKey, k) == true }
    }

    private fun open(key: String): InputStream? {
        val ref = NodeRef.fromKey(key) ?: return null
        val src = known[ref.sourceId] ?: return null
        return (sources.backend(src).openRead(ref) as? StorageResult.Ok)?.value
    }

    private fun <T> read(key: String, block: (InputStream) -> T): T? = try { open(key)?.use(block) } catch (e: Exception) { null }

    private fun sample(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (total < buf.size) { val n = input.read(buf, total, buf.size - total); if (n < 0) break; total += n }
        md.update(buf, 0, total)
        return hex(md.digest())
    }

    private fun full(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return hex(md.digest())
    }

    private fun bytesEqual(a: String, b: String, cancelled: () -> Boolean = { false }): Boolean? {
        val ia = try { open(a) } catch (e: Exception) { null } ?: return null
        val ib = try { open(b) } catch (e: Exception) { null } ?: run { ia.close(); return null }
        return try { ia.use { x -> ib.use { y -> sameStreams(x, y, cancelled) } } } catch (e: Exception) { null }
    }

    private fun sameStreams(x: InputStream, y: InputStream, cancelled: () -> Boolean): Boolean {
        val ba = ByteArray(128 * 1024)
        val bb = ByteArray(128 * 1024)
        while (true) {
            if (cancelled()) return false
            val na = fill(x, ba)
            val nb = fill(y, bb)
            if (na != nb) return false
            if (na == 0) return true
            for (i in 0 until na) if (ba[i] != bb[i]) return false
        }
    }

    private fun fill(s: InputStream, buf: ByteArray): Int {
        var t = 0
        while (t < buf.size) { val n = s.read(buf, t, buf.size - t); if (n < 0) break; t += n }
        return t
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
