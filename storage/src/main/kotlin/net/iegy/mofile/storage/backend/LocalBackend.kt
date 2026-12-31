package net.iegy.mofile.storage.backend

import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.FileNames
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/**
 * Local filesystem backend (full flavor with all-files access, or app-private dirs).
 * Node id = absolute path under the registered root. Symbolic links are excluded.
 */
class LocalBackend(private val sourceId: String, rootPath: String) : StorageBackend {
    val root: File = File(rootPath).absoluteFile

    private val canonicalRoot by lazy { root.canonicalFile }

    private fun ref(f: File) = NodeRef(sourceId, f.absolutePath)
    fun fileOf(ref: NodeRef): File = File(ref.id)

    private fun inside(f: File): Boolean {
        val p = f.absolutePath
        val r = root.absolutePath
        return p == r || p.startsWith(r.trimEnd('/') + "/")
    }

    /**
     * [dirWritable] is the parent folder's writability when the caller already knows it (a listing): checking
     * access three times per child on shared storage (a FUSE filesystem) made big folders and indexing slow.
     */
    private fun entry(f: File, parent: NodeRef?, dirWritable: Boolean? = null): Entry? {
        val attrs = try {
            Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (e: Exception) {
            return null
        }
        if (!attrs.isDirectory && !attrs.isRegularFile) return null
        val isDir = attrs.isDirectory
        val parentWritable = dirWritable ?: (f.parentFile?.canWrite() ?: false)
        val writable = dirWritable ?: f.canWrite()
        val readable = if (dirWritable != null && !isDir) true else f.canRead()
        return Entry(
            ref = ref(f),
            parent = parent,
            name = f.name,
            isDirectory = isDir,
            mime = if (isDir) null else FileNames.guessMime(f.name),
            size = if (isDir || attrs.isSymbolicLink) null else attrs.size(),
            modified = attrs.lastModifiedTime().toMillis().takeIf { it > 0 },
            caps = Capabilities(
                canRead = readable,
                canWrite = writable && !isDir,
                canDelete = parentWritable,
                canRename = parentWritable,
                canMove = parentWritable,
                canCreateChild = isDir && writable,
            ),
        )
    }

    private inline fun <T> guard(block: () -> StorageResult<T>): StorageResult<T> = try {
        block()
    } catch (e: SecurityException) {
        StorageResult.Failure(ErrorCode.ACCESS_DENIED, e.javaClass.simpleName)
    } catch (e: FileAlreadyExistsException) {
        StorageResult.Failure(ErrorCode.ALREADY_EXISTS)
    } catch (e: NoSuchFileException) {
        StorageResult.Failure(ErrorCode.NOT_FOUND)
    } catch (e: FileNotFoundException) {
        StorageResult.Failure(if ((e.message ?: "").contains("EACCES")) ErrorCode.ACCESS_DENIED else ErrorCode.NOT_FOUND)
    } catch (e: java.nio.file.AccessDeniedException) {
        StorageResult.Failure(ErrorCode.ACCESS_DENIED)
    } catch (e: IOException) {
        StorageResult.Failure(IoErrors.map(e), e.javaClass.simpleName)
    }

    private fun checkScope(ref: NodeRef): File? {
        if (ref.sourceId != sourceId) return null
        val file = fileOf(ref)
        if (!inside(file) || file.path != ref.id || file.toPath().normalize() != file.toPath()) return null
        return try {
            val expected = canonicalRoot.toPath().resolve(root.toPath().relativize(file.toPath()))
            file.takeIf { !Files.isSymbolicLink(it.toPath()) && it.canonicalFile.toPath() == expected }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    override fun list(dir: NodeRef): StorageResult<List<Entry>> = guard {
        val d = checkScope(dir) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (!d.exists()) return@guard StorageResult.Failure(ErrorCode.NOT_FOUND)
        val kids = d.listFiles() ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "list denied")
        val dw = d.canWrite()
        StorageResult.Ok(kids.mapNotNull { entry(it, dir, dw) })
    }

    override fun stat(ref: NodeRef): StorageResult<Entry> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        val parent = f.parentFile?.takeIf { inside(it) }?.let { ref(it) }
        entry(f, parent)?.let { StorageResult.Ok(it) } ?: StorageResult.Failure(ErrorCode.NOT_FOUND)
    }

    override fun findChild(dir: NodeRef, name: String): StorageResult<Entry?> = guard {
        val d = checkScope(dir) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) {
            return@guard StorageResult.Failure(ErrorCode.INVALID_NAME)
        }
        val exact = File(d, name)
        if (Files.exists(exact.toPath(), LinkOption.NOFOLLOW_LINKS)) return@guard StorageResult.Ok(entry(exact, dir))
        // Shared storage is case-insensitive on most devices; report a case-variant as a conflict too.
        val variant = d.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) }
        StorageResult.Ok(variant?.let { entry(it, dir) })
    }

    override fun openRead(ref: NodeRef): StorageResult<InputStream> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        StorageResult.Ok(FileInputStream(f))
    }

    override fun createExclusive(parent: NodeRef, name: String, mime: String?, directory: Boolean, assumeAbsent: Boolean): StorageResult<Entry> = guard {
        val d = checkScope(parent) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (FileNames.validate(name) != null) return@guard StorageResult.Failure(ErrorCode.INVALID_NAME, name)
        val f = File(d, name)
        if (!assumeAbsent) {
            val conflict = findChild(parent, name)
            if (conflict is StorageResult.Ok && conflict.value != null) return@guard StorageResult.Failure(ErrorCode.ALREADY_EXISTS, name)
        }
        // createDirectory/createFile are themselves exclusive (FileAlreadyExistsException), so a racing
        // creator can never be overwritten.
        if (directory) Files.createDirectory(f.toPath()) else Files.createFile(f.toPath())
        entry(f, parent)?.let { StorageResult.Ok(it) } ?: StorageResult.Failure(ErrorCode.IO)
    }

    override fun openWrite(ref: NodeRef): StorageResult<OutputStream> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (!f.isFile) return@guard StorageResult.Failure(ErrorCode.NOT_FOUND)
        StorageResult.Ok(FileOutputStream(f, false))
    }

    override fun openChannel(ref: NodeRef): StorageResult<FileChannel> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        StorageResult.Ok(FileInputStream(f).channel)
    }

    override fun sync(ref: NodeRef): StorageResult<Unit> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        FileOutputStream(f, true).use { it.fd.sync() } // append mode: opens without touching the content
        StorageResult.Ok(Unit)
    }

    override fun setModified(ref: NodeRef, millis: Long): StorageResult<Unit> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (f.setLastModified(millis)) StorageResult.Ok(Unit) else StorageResult.Failure(ErrorCode.IO, "set date")
    }

    override fun rename(ref: NodeRef, newName: String): StorageResult<Entry> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (FileNames.validate(newName) != null) return@guard StorageResult.Failure(ErrorCode.INVALID_NAME, newName)
        if (f == root) return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        val target = File(f.parentFile, newName)
        val caseOnly = f.name.equals(newName, ignoreCase = true) && f.name != newName
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            (!caseOnly || !Files.isSameFile(f.toPath(), target.toPath()) || f.parentFile?.list()?.contains(newName) == true)
        ) {
            return@guard StorageResult.Failure(ErrorCode.ALREADY_EXISTS, newName)
        }
        if (caseOnly) {
            // Two-step via a unique temporary name so case-insensitive filesystems never replace anything.
            val tmp = File(f.parentFile, ".mofile-case-" + System.nanoTime())
            Files.move(f.toPath(), tmp.toPath())
            try {
                Files.move(tmp.toPath(), target.toPath())
            } catch (e: IOException) {
                Files.move(tmp.toPath(), f.toPath())
                throw e
            }
        } else {
            Files.move(f.toPath(), target.toPath()) // no REPLACE_EXISTING: never overwrite
        }
        stat(ref(target))
    }

    override fun move(ref: NodeRef, newParent: NodeRef): StorageResult<Entry> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        val d = checkScope(newParent) ?: return@guard StorageResult.Unsupported("cross-source move")
        if (f == root) return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        val target = File(d, f.name)
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) return@guard StorageResult.Failure(ErrorCode.ALREADY_EXISTS, f.name)
        try {
            // Only atomic rename semantics count as a "move"; anything else is copy+verify+delete in the engine.
            Files.move(f.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            return@guard StorageResult.Unsupported("atomic move")
        }
        stat(ref(target))
    }

    override fun deleteEmptyDirectory(ref: NodeRef): StorageResult<Unit> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        if (f == root || !Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        }
        Files.delete(f.toPath())
        StorageResult.Ok(Unit)
    }

    override fun delete(ref: NodeRef): StorageResult<Unit> = guard {
        val f = checkScope(ref) ?: return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "outside source")
        if (f.absolutePath == root.absolutePath) return@guard StorageResult.Failure(ErrorCode.ACCESS_DENIED, "root")
        deleteTree(f)
        StorageResult.Ok(Unit)
    }

    /** Depth-first delete that never follows symbolic links. */
    private fun deleteTree(f: File) {
        val p = f.toPath()
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            f.listFiles()?.forEach { deleteTree(it) }
        }
        Files.delete(p)
    }

    override fun freeSpace(ref: NodeRef): Long? = try {
        checkScope(ref)?.let { if (it.isDirectory) it else it.parentFile ?: it }?.usableSpace?.takeIf { it > 0 }
    } catch (e: Exception) {
        null
    }

    override fun ancestors(ref: NodeRef): List<NodeRef>? {
        var f: File? = checkScope(ref) ?: return null
        val out = ArrayList<NodeRef>()
        while (f != null && inside(f)) {
            out += ref(f)
            if (f.absolutePath == root.absolutePath) return out
            f = f.parentFile
        }
        return null
    }
}
