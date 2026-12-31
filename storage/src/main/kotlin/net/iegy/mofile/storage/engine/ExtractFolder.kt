package net.iegy.mofile.storage.engine

import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.backend.getOrNull
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.zip.ZipBudget
import net.iegy.mofile.core.zip.ZipGuard
import net.iegy.mofile.core.zip.ZipLimits
import net.iegy.mofile.core.zip.ZipPathCheck
import java.io.IOException
import java.io.OutputStream

/**
 * The new folder an archive is unpacked into, whatever kind of archive it is. Every name passes [ZipGuard], and entries,
 * real bytes and depth are counted, so no archive can write outside the folder or fill the phone.
 */
internal class ExtractFolder(
    private val db: StorageBackend, val root: Entry, private val limits: ZipLimits,
    private val onBytes: (Long) -> Unit, private val cancelled: () -> Boolean,
) {
    val rejected = ArrayList<String>()
    var written = 0
        private set
    /** Why it stopped early. */
    var code: ErrorCode? = null
    private val budget = ZipBudget(limits)
    private val dirs = hashMapOf("" to root.ref)
    // Names used so far in each folder. The root is new and ours, so nothing has to be listed again per file.
    private val used = HashMap<String, MutableSet<String>>()

    private class Halt : IOException()

    private fun dirFor(segments: List<String>): NodeRef? {
        var cur = ""
        var ref = root.ref
        for (seg in segments) {
            val next = if (cur.isEmpty()) seg else "$cur/$seg"
            ref = dirs[next.lowercase()] ?: run {
                if (!used.getOrPut(cur.lowercase()) { HashSet() }.add(seg.lowercase())) return null // a file has this name
                val d = db.createExclusive(ref, seg, null, directory = true, assumeAbsent = true).getOrNull()?.ref ?: return null
                dirs[next.lowercase()] = d
                d
            }
            cur = next
        }
        return ref
    }

    /** Counts an entry, wanted or not. False means stop. */
    fun step(): Boolean {
        if (cancelled()) code = ErrorCode.CANCELLED else if (!budget.onEntry()) code = ErrorCode.TOO_LARGE
        return code == null
    }

    /**
     * Writes one entry; [name] ends with "/" for a folder. [content] writes the bytes and may throw. A file that did not
     * finish is removed. False means stop, and [code] says why.
     */
    fun put(name: String, modified: Long?, content: (OutputStream) -> Unit): Boolean {
        val path = name.trimEnd('/')
        val c = ZipGuard.check(name, limits)
        if (c !is ZipPathCheck.Ok) { rejected += path; return true }
        if (c.isDirectory) { if (dirFor(c.segments) == null) rejected += path; return true }
        val parent = dirFor(c.segments.dropLast(1))
        val names = used.getOrPut(c.segments.dropLast(1).joinToString("/").lowercase()) { HashSet() }
        val leaf = FileNames.keepBothName(c.segments.last()) { it.lowercase() in names }
        val f = if (parent == null || leaf == null) null else {
            names += leaf.lowercase()
            db.createExclusive(parent, leaf, FileNames.guessMime(leaf), directory = false, assumeAbsent = true).getOrNull()
        }
        if (f == null) { rejected += path; return true }
        var whole = false
        try {
            val out = db.openWrite(f.ref).getOrNull() ?: throw IOException()
            out.use { o ->
                content(object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (cancelled()) { code = ErrorCode.CANCELLED; throw Halt() }
                        if (!budget.onBytes(len.toLong())) { code = ErrorCode.TOO_LARGE; throw Halt() }
                        o.write(b, off, len)
                        onBytes(budget.bytes)
                    }
                })
            }
            whole = code == null
        } catch (_: Halt) {
        } finally {
            if (!whole) db.delete(f.ref)
        }
        if (!whole) return false
        modified?.takeIf { it > 0 }?.let { db.setModified(f.ref, it) }
        written++
        return true
    }

    companion object {
        /** Makes the folder beside whatever is there already, or says why not. */
        fun create(db: StorageBackend, parent: NodeRef, wanted: String): StorageResult<Entry> {
            val names = db.list(parent).getOrNull()?.map { it.name.lowercase() }?.toSet() ?: return StorageResult.Failure(ErrorCode.IO)
            val name = FileNames.keepBothName(wanted) { it.lowercase() in names } ?: return StorageResult.Failure(ErrorCode.IO)
            return db.createExclusive(parent, name, null, directory = true)
        }
    }
}
