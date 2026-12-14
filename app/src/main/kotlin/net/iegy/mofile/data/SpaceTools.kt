package net.iegy.mofile.data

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
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.storage.repo.SourceRepository
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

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
    private val hashCache = ConcurrentHashMap<String, String>()
    private val known = ConcurrentHashMap<String, Source>()

    suspend fun report(sourceIds: List<String>, oldDays: Int, largeMb: Int): SpaceView = withContext(Dispatchers.Default) {
        val srcs = sourceIds.mapNotNull { sources.get(it) }
        srcs.forEach { known[it.id] = it }
        val files = ArrayList<ScanFile>()
        val folderKeys = HashMap<String, String>()
        val rows = HashMap<String, IndexedEntryEntity>()
        for (s in srcs) {
            folderKeys["/${s.id}"] = s.rootRef.key()
            for (r in db.index().allOfSource(s.id)) {
                currentCoroutineContext().ensureActive()
                if (r.isDir) { folderKeys["/${s.id}/${r.path.trim('/')}"] = r.refKey; continue }
                rows[r.refKey] = r
                val dir = r.path.trim('/').substringBeforeLast('/', "")
                files += ScanFile(r.refKey, if (dir.isEmpty()) "/${s.id}" else "/${s.id}/$dir", r.originalName, r.size, r.modified)
            }
        }
        val rep = SpaceAnalysis.report(files, System.currentTimeMillis(), oldDays, largeMb.toLong() * 1_000_000L)
        SpaceView(rep, srcs, folderKeys, rows, System.currentTimeMillis())
    }

    suspend fun duplicates(view: SpaceView, minBytes: Long = 1): List<DupGroup> = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val byId = view.sources.associateBy { it.id }
        val cands = view.rows.values.mapNotNull { r ->
            val size = r.size ?: return@mapNotNull null
            if (size < minBytes) return@mapNotNull null
            val s = byId[r.sourceId] ?: return@mapNotNull null
            val ref = NodeRef.fromKey(r.refKey) ?: return@mapNotNull null
            DupCandidate(r.refKey, Identity.physicalPath(s, ref) ?: ("ref:" + r.refKey), size)
        }
        val sameSize = cands.groupBy { it.size }.values.filter { it.size > 1 }.sumOf { it.size }
        _dup.value = DupProgress(true, 0, sameSize, false)
        var hashed = 0
        val finder = DuplicateFinder(
            sampleHash = { c -> read(c.key) { sample(it) } },
            fullHash = { c ->
                val r = view.rows[c.key]
                val ck = "${c.key}|${c.size}|${r?.modified}"
                (hashCache[ck] ?: read(c.key) { full(it) }?.also { hashCache[ck] = it }).also {
                    hashed++
                    _dup.value = DupProgress(true, hashed, sameSize, false)
                }
            },
            bytesEqual = { a, b -> bytesEqual(a.key, b.key) },
            isCancelled = { !ctx.isActive },
        )
        try {
            val groups = finder.find(cands).sortedByDescending { it.potentialSavings }
            ctx.ensureActive()
            _dup.value = DupProgress(false, hashed, sameSize, true)
            groups
        } finally {
            if (_dup.value.running) _dup.value = _dup.value.copy(running = false)
        }
    }

    /** Re-check at execution time: every listed file must still hash the same as the one kept. Bypasses the cache. */
    suspend fun stillIdentical(keepKey: String, others: List<String>): Boolean = withContext(Dispatchers.IO) {
        (others + keepKey).mapNotNull { NodeRef.fromKey(it)?.sourceId }.distinct().forEach { id -> sources.get(id)?.let { known[id] = it } }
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

    private fun bytesEqual(a: String, b: String): Boolean? {
        val ia = try { open(a) } catch (e: Exception) { null } ?: return null
        val ib = try { open(b) } catch (e: Exception) { null } ?: run { ia.close(); return null }
        return try { ia.use { x -> ib.use { y -> sameStreams(x, y) } } } catch (e: Exception) { null }
    }

    private fun sameStreams(x: InputStream, y: InputStream): Boolean {
        val ba = ByteArray(128 * 1024)
        val bb = ByteArray(128 * 1024)
        while (true) {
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
