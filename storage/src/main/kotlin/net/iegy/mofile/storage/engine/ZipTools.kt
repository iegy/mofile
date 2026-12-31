package net.iegy.mofile.storage.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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
import net.iegy.mofile.core.zip.ZipDirectory
import net.iegy.mofile.core.zip.ZipGuard
import net.iegy.mofile.core.zip.ZipInfo
import net.iegy.mofile.core.zip.ZipLimits
import net.iegy.mofile.core.zip.ZipPathCheck
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ZipItem(val path: String, val size: Long?, val isDir: Boolean, val rejected: String?)
/** [locked]: a password is needed (or the one given is wrong); [items] is empty when even the names are hidden. */
data class ZipListing(val items: List<ZipItem>, val unsupported: Boolean, val truncated: Boolean, val locked: Boolean = false, val code: ErrorCode? = null)
data class ZipOutcome(val ok: Boolean, val code: ErrorCode? = null, val result: Entry? = null, val written: Int = 0, val rejected: List<String> = emptyList())

/**
 * ZIP create, browse and selective extract (spec §5). Originals are never deleted. It takes no lane: it only ever
 * writes a new file or a new folder of its own, so it can run beside a copy. RAR and 7z are read by [ArchiveTools].
 */
class ZipTools(
    private val sources: SourceAccess,
    private val limits: ZipLimits = ZipLimits(),
) {
    private suspend fun backendFor(ref: NodeRef): StorageBackend? {
        val s = sources.source(ref.sourceId) ?: return null
        if (sources.accessOf(s) != AccessState.GRANTED) return null
        return sources.backendFor(s)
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
    ): ZipOutcome = withContext(Dispatchers.IO) {
        val db = backendFor(destDir) ?: return@withContext ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        var finalName = uniqueName(db, destDir, if (archiveName.endsWith(".zip", true)) archiveName else "$archiveName.zip")
            ?: return@withContext ZipOutcome(false, ErrorCode.IO)
        val tmpName = ".mofile-tmp-" + UUID.randomUUID().toString().take(8) + "-" + finalName
        val tmp = when (val r = db.createExclusive(destDir, tmpName, "application/zip", directory = false, assumeAbsent = true)) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> return@withContext ZipOutcome(false, r.code)
            is StorageResult.Unsupported -> return@withContext ZipOutcome(false, ErrorCode.UNAVAILABLE)
        }
        val destination = sources.source(destDir.sourceId)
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
                    add(b, sources.source(r.sourceId) ?: throw ZipIo(ErrorCode.ACCESS_DENIED), e, "")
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
            return@withContext ZipOutcome(false, code)
        }
        var renamed = db.rename(tmp.ref, finalName)
        if (renamed is StorageResult.Failure && renamed.code == ErrorCode.ALREADY_EXISTS) { // taken while we were packing
            finalName = uniqueName(db, destDir, finalName) ?: finalName
            renamed = db.rename(tmp.ref, finalName)
        }
        val final = when (val r = renamed) {
            is StorageResult.Ok -> r.value
            is StorageResult.Unsupported -> tmp
            // The working name is hidden: calling this "done" would leave an archive the person can't see.
            is StorageResult.Failure -> { db.delete(tmp.ref); return@withContext ZipOutcome(false, r.code) }
        }
        ZipOutcome(true, result = final, written = count)
    }

    private fun directory(b: StorageBackend, zip: NodeRef): List<ZipInfo>? =
        (b.openChannel(zip) as? StorageResult.Ok)?.value?.use { ZipDirectory.read(it) }

    suspend fun list(zip: Entry): ZipListing = withContext(Dispatchers.IO) {
        val b = backendFor(zip.ref) ?: return@withContext ZipListing(emptyList(), true, false)
        directory(b, zip.ref)?.let { all ->
            val items = all.take(limits.maxEntries).map {
                ZipItem(it.name.trimEnd('/'), it.size, it.isDirectory, (ZipGuard.check(it.name, limits) as? ZipPathCheck.Rejected)?.reason)
            }
            return@withContext ZipListing(items, all.any { it.encrypted }, all.size > items.size)
        }
        streamList(b, zip)
    }

    /** Reads the whole archive. Only for providers that can't jump to the end of a file. */
    private suspend fun streamList(b: StorageBackend, zip: Entry): ZipListing {
        val ins = (b.openRead(zip.ref) as? StorageResult.Ok)?.value ?: return ZipListing(emptyList(), true, false)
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
                        currentCoroutineContext().ensureActive()
                        val n = z.read(buf)
                        if (n < 0) break
                        if (!budget.onBytes(n.toLong())) { truncated = true; break@entries }
                    }
                }
            }
        } catch (_: Exception) {
            unsupported = true
        }
        return ZipListing(items, unsupported, truncated)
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
    ): ZipOutcome = withContext(Dispatchers.IO) {
        val src = backendFor(zip.ref) ?: return@withContext ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        val db = backendFor(destParent) ?: return@withContext ZipOutcome(false, ErrorCode.ACCESS_DENIED)
        // Everything that can be known up front is checked before a single file is written.
        val dir = directory(src, zip.ref)
        fun wanted(path: String) = selected == null || selected.any { path == it || path.startsWith("$it/") }
        if (dir != null) {
            if (dir.any { it.encrypted }) return@withContext ZipOutcome(false, ErrorCode.UNAVAILABLE)
            val need = dir.filter { wanted(it.name.trimEnd('/')) }.fold(0L) { a, x -> safeAdd(a, x.size) }
            if (dir.size > limits.maxEntries || need > limits.maxTotalBytes) return@withContext ZipOutcome(false, ErrorCode.TOO_LARGE)
            val free = db.freeSpace(destParent)
            if (free != null && free < need) return@withContext ZipOutcome(false, ErrorCode.NO_SPACE)
        }
        val realName = dir?.associate { it.streamName to it.name }
        val root = when (val r = ExtractFolder.create(db, destParent, folderName)) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> return@withContext ZipOutcome(false, r.code)
            is StorageResult.Unsupported -> return@withContext ZipOutcome(false, ErrorCode.UNAVAILABLE)
        }
        val ins: InputStream = (src.openRead(zip.ref) as? StorageResult.Ok)?.value ?: return@withContext ZipOutcome(false, ErrorCode.IO, root)
        val folder = ExtractFolder(db, root, limits, onBytes, cancelled)
        try {
            // With the directory at hand names are matched byte for byte, so an old code page can't break reading.
            (if (realName != null) ZipInputStream(ins.buffered(), Charsets.ISO_8859_1) else ZipInputStream(ins.buffered())).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (!folder.step()) break
                    val entryName = realName?.get(e.name) ?: e.name
                    if (!wanted(entryName.trimEnd('/'))) continue
                    if (!folder.put(entryName, e.time) { o -> z.copyTo(o, 64 * 1024) }) break
                }
            }
        } catch (_: ZipException) {
            folder.code = folder.code ?: ErrorCode.UNAVAILABLE
        } catch (_: Exception) {
            folder.code = folder.code ?: ErrorCode.IO
        }
        ZipOutcome(folder.code == null, folder.code, root, folder.written, folder.rejected)
    }

    private class CancelledZip : Exception()
    private class ZipIo(val code: ErrorCode) : Exception()
}
