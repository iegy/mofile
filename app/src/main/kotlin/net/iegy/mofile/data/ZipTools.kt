package net.iegy.mofile.data

import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.util.safeAdd
import net.iegy.mofile.core.zip.ZipBudget
import net.iegy.mofile.core.zip.ZipGuard
import net.iegy.mofile.core.zip.ZipLimits
import net.iegy.mofile.core.zip.ZipPathCheck
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.storage.engine.OperationEngine
import net.iegy.mofile.storage.repo.SourceRepository

data class ZipItem(val path: String, val size: Long?, val isDir: Boolean, val rejected: String?)
data class ZipListing(val items: List<ZipItem>, val unsupported: Boolean, val truncated: Boolean)
data class ZipOutcome(val ok: Boolean, val code: ErrorCode? = null, val result: Entry? = null, val written: Int = 0, val rejected: List<String> = emptyList())

/** ZIP create, browse and selective extract (spec §5). Originals are never deleted. */
class ZipTools(
    private val sources: SourceRepository,
    private val engine: OperationEngine,
    private val limits: ZipLimits = ZipLimits(),
) {
    private suspend fun backendFor(ref: NodeRef): StorageBackend? {
        val s = sources.get(ref.sourceId) ?: return null
        if (sources.checkAccess(s) != AccessState.GRANTED) return null
        return sources.backend(s)
    }

    private fun uniqueName(b: StorageBackend, dir: NodeRef, wanted: String): String? {
        val names = (b.list(dir) as? StorageResult.Ok)?.value?.map { it.name.lowercase() }?.toSet() ?: return null
        return FileNames.keepBothName(wanted) { it.lowercase() in names }
    }

    suspend fun create(
        refs: List<NodeRef>,
        destDir: NodeRef,
        archiveName: String,
        onBytes: (Long) -> Unit,
        cancelled: () -> Boolean,
    ): ZipOutcome = engine.exclusive {
        val db = backendFor(destDir) ?: return@exclusive ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        val finalName = uniqueName(db, destDir, if (archiveName.endsWith(".zip", true)) archiveName else "$archiveName.zip")
            ?: return@exclusive ZipOutcome(false, ErrorCode.IO)
        val tmpName = ".mofile-tmp-" + UUID.randomUUID().toString().take(8) + "-" + finalName
        val tmp = when (val r = db.createExclusive(destDir, tmpName, "application/zip", directory = false, assumeAbsent = true)) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> return@exclusive ZipOutcome(false, r.code)
            is StorageResult.Unsupported -> return@exclusive ZipOutcome(false, ErrorCode.UNAVAILABLE)
        }
        val destination = sources.get(destDir.sourceId)
        val tempIdentity = destination?.let { Identity.identityKey(it, tmp.ref) }
        var ok = false
        var count = 0
        var code: ErrorCode? = null
        try {
            val out = (db.openWrite(tmp.ref) as? StorageResult.Ok)?.value ?: throw ZipIo(ErrorCode.IO)
            ZipOutputStream(out.buffered()).use { zos ->
                var bytes = 0L
                val visited = HashSet<NodeRef>()
                suspend fun add(b: StorageBackend, source: net.iegy.mofile.core.model.Source, e: Entry, prefix: String) {
                    if (e.ref == tmp.ref || (e.name == tmp.name && Identity.identityKey(source, e.ref) == tempIdentity)) return
                    if (e.isDirectory && !visited.add(e.ref)) throw ZipIo(ErrorCode.TARGET_INSIDE_SOURCE)
                    if (cancelled()) throw CancelledZip()
                    val path = if (prefix.isEmpty()) e.name else "$prefix/${e.name}"
                    if (ZipGuard.check(path, limits) is ZipPathCheck.Rejected) throw ZipIo(ErrorCode.INVALID_NAME)
                    if (e.isDirectory) {
                        zos.putNextEntry(ZipEntry("$path/").apply { e.modified?.let { time = it } })
                        zos.closeEntry()
                        val kids = (b.list(e.ref) as? StorageResult.Ok)?.value ?: throw ZipIo(ErrorCode.IO)
                        for (k in kids) add(b, source, k, path)
                    } else {
                        zos.putNextEntry(ZipEntry(path).apply { e.modified?.let { time = it } })
                        val ins = (b.openRead(e.ref) as? StorageResult.Ok)?.value ?: throw ZipIo(ErrorCode.NOT_FOUND)
                        ins.use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled()) throw CancelledZip()
                                val n = input.read(buf)
                                if (n < 0) break
                                zos.write(buf, 0, n)
                                bytes = safeAdd(bytes, n.toLong())
                                onBytes(bytes)
                            }
                        }
                        zos.closeEntry()
                        count++
                    }
                }
                for (r in refs) {
                    val b = backendFor(r) ?: throw ZipIo(ErrorCode.ACCESS_DENIED)
                    val e = (b.stat(r) as? StorageResult.Ok)?.value ?: throw ZipIo(ErrorCode.NOT_FOUND)
                    add(b, sources.get(r.sourceId) ?: throw ZipIo(ErrorCode.ACCESS_DENIED), e, "")
                }
            }
            ok = true
        } catch (_: CancelledZip) {
            code = ErrorCode.CANCELLED
        } catch (z: ZipIo) {
            code = z.code
        } catch (_: Exception) {
            code = ErrorCode.IO
        }
        if (!ok) {
            db.delete(tmp.ref) // our own partial output only
            return@exclusive ZipOutcome(false, code)
        }
        val final = when (val r = db.rename(tmp.ref, finalName)) {
            is StorageResult.Ok -> r.value
            else -> tmp
        }
        ZipOutcome(true, result = final, written = count)
    }

    suspend fun list(zip: Entry): ZipListing = withContext(Dispatchers.IO) {
        val b = backendFor(zip.ref) ?: return@withContext ZipListing(emptyList(), true, false)
        val ins = (b.openRead(zip.ref) as? StorageResult.Ok)?.value ?: return@withContext ZipListing(emptyList(), true, false)
        val items = ArrayList<ZipItem>()
        var unsupported = false
        var truncated = false
        try {
            val buf = ByteArray(64 * 1024)
            val budget = ZipBudget(limits)
            ZipInputStream(ins.buffered()).use { z ->
                entries@ while (true) {
                    val e = z.nextEntry ?: break
                    if (items.size >= limits.maxEntries) { truncated = true; break }
                    val check = ZipGuard.check(e.name, limits)
                    items += ZipItem(e.name.trimEnd('/'), e.size.takeIf { it >= 0 }, e.isDirectory, (check as? ZipPathCheck.Rejected)?.reason)
                    while (true) {
                        ensureActive()
                        val n = z.read(buf)
                        if (n < 0) break
                        if (!budget.onBytes(n.toLong())) { truncated = true; break@entries }
                    }
                }
            }
        } catch (_: Exception) {
            unsupported = true
        }
        ZipListing(items, unsupported, truncated)
    }

    /**
     * Extracts [selected] paths (or everything when null) into a NEW folder under [destParent].
     * Every entry passes ZipGuard; actual streamed bytes, entry count and depth are budgeted.
     */
    suspend fun extract(
        zip: Entry,
        selected: Set<String>?,
        destParent: NodeRef,
        folderName: String,
        onBytes: (Long) -> Unit,
        cancelled: () -> Boolean,
    ): ZipOutcome = engine.exclusive {
        val src = backendFor(zip.ref) ?: return@exclusive ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        val db = backendFor(destParent) ?: return@exclusive ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        val name = uniqueName(db, destParent, folderName) ?: return@exclusive ZipOutcome(false, ErrorCode.IO)
        val root = when (val r = db.createExclusive(destParent, name, null, directory = true)) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> return@exclusive ZipOutcome(false, r.code)
            is StorageResult.Unsupported -> return@exclusive ZipOutcome(false, ErrorCode.UNAVAILABLE)
        }
        val dirs = HashMap<String, NodeRef>()
        dirs[""] = root.ref
        val budget = ZipBudget(limits)
        val rejected = ArrayList<String>()
        var partial: NodeRef? = null
        var written = 0
        var code: ErrorCode? = null
        fun dirFor(segments: List<String>): NodeRef? {
            var cur = ""
            var ref = root.ref
            for (seg in segments) {
                val next = if (cur.isEmpty()) seg else "$cur/$seg"
                val known = dirs[next.lowercase()]
                ref = if (known != null) known else {
                    val existing = (db.findChild(ref, seg) as? StorageResult.Ok)?.value
                    val d = when {
                        existing != null && existing.isDirectory -> existing.ref
                        existing != null -> return null
                        else -> (db.createExclusive(ref, seg, null, directory = true) as? StorageResult.Ok)?.value?.ref ?: return null
                    }
                    dirs[next.lowercase()] = d
                    d
                }
                cur = next
            }
            return ref
        }
        val ins: InputStream = (src.openRead(zip.ref) as? StorageResult.Ok)?.value ?: return@exclusive ZipOutcome(false, ErrorCode.IO, root)
        try {
            ZipInputStream(ins.buffered()).use { z ->
                var bytes = 0L
                while (true) {
                    if (cancelled()) { code = ErrorCode.CANCELLED; break }
                    val e = z.nextEntry ?: break
                    if (!budget.onEntry()) { code = ErrorCode.TOO_LARGE; break }
                    val path = e.name.trimEnd('/')
                    if (selected != null && selected.none { path == it || path.startsWith("$it/") }) continue
                    when (val c = ZipGuard.check(e.name, limits)) {
                        is ZipPathCheck.Rejected -> { rejected += path; continue }
                        is ZipPathCheck.Ok -> {
                            if (c.isDirectory) { if (dirFor(c.segments) == null) rejected += path; continue }
                            val parent = dirFor(c.segments.dropLast(1))
                            if (parent == null) { rejected += path; continue }
                            val leaf = uniqueName(db, parent, c.segments.last())
                            if (leaf == null) { rejected += path; continue }
                            val f = (db.createExclusive(parent, leaf, FileNames.guessMime(leaf), directory = false) as? StorageResult.Ok)?.value
                            if (f == null) { rejected += path; continue }
                            partial = f.ref
                            val out = (db.openWrite(f.ref) as? StorageResult.Ok)?.value
                            if (out == null) { code = ErrorCode.IO; break }
                            var over = false
                            out.use { o ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (cancelled()) break
                                    val n = z.read(buf)
                                    if (n < 0) break
                                    if (!budget.onBytes(n.toLong())) { over = true; break }
                                    o.write(buf, 0, n)
                                    bytes = safeAdd(bytes, n.toLong())
                                    onBytes(bytes)
                                }
                            }
                            if (over) { code = ErrorCode.TOO_LARGE; break }
                            if (cancelled()) { code = ErrorCode.CANCELLED; break }
                            partial = null
                            written++
                        }
                    }
                }
            }
        } catch (_: ZipException) {
            code = code ?: ErrorCode.UNAVAILABLE
        } catch (_: Exception) {
            code = code ?: ErrorCode.IO
        }
        partial?.let { db.delete(it) }
        ZipOutcome(code == null, code, root, written, rejected)
    }

    private class CancelledZip : Exception()
    private class ZipIo(val code: ErrorCode) : Exception()
}
