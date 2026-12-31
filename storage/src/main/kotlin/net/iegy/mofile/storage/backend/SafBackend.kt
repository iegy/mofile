package net.iegy.mofile.storage.backend

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.io.SyncFailedException
import java.nio.channels.FileChannel

/**
 * Storage Access Framework backend for one persisted tree grant.
 * Node ids are provider document ids; they are opaque and may change after rename/move.
 * All columns are requested in one query per directory (no per-row queries).
 */
class SafBackend(
    private val resolver: ContentResolver,
    private val sourceId: String,
    val treeUri: Uri,
) : StorageBackend {

    val rootDocId: String = DocumentsContract.getTreeDocumentId(treeUri)

    private fun docUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)

    fun uriOf(ref: NodeRef): Uri = docUri(ref.id)

    private fun ref(id: String) = NodeRef(sourceId, id)

    private fun entryFrom(c: Cursor, parent: NodeRef?): Entry {
        val id = c.getString(0)
        val name = c.getString(1) ?: id
        val mime = c.getString(2)
        val size = if (c.isNull(3)) null else c.getLong(3).takeIf { it >= 0 }
        val modified = if (c.isNull(4)) null else c.getLong(4).takeIf { it > 0 }
        val flags = if (c.isNull(5)) 0 else c.getInt(5)
        val isDir = mime == Document.MIME_TYPE_DIR
        val caps = Capabilities(
            canRead = true,
            canWrite = flags and Document.FLAG_SUPPORTS_WRITE != 0,
            canDelete = flags and Document.FLAG_SUPPORTS_DELETE != 0,
            canRename = flags and Document.FLAG_SUPPORTS_RENAME != 0,
            canMove = flags and Document.FLAG_SUPPORTS_MOVE != 0,
            canCreateChild = isDir && flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0,
        )
        return Entry(ref(id), parent, name, isDir, if (isDir) null else mime, if (isDir) null else size, modified, caps)
    }

    private inline fun <T> guard(block: () -> StorageResult<T>): StorageResult<T> = try {
        block()
    } catch (e: SecurityException) {
        StorageResult.Failure(ErrorCode.ACCESS_DENIED, e.javaClass.simpleName)
    } catch (e: FileNotFoundException) {
        StorageResult.Failure(ErrorCode.NOT_FOUND, e.javaClass.simpleName)
    } catch (e: IllegalArgumentException) {
        StorageResult.Failure(ErrorCode.NOT_FOUND, e.javaClass.simpleName)
    } catch (e: UnsupportedOperationException) {
        StorageResult.Unsupported(e.message ?: "operation")
    } catch (e: android.os.OperationCanceledException) {
        StorageResult.Failure(ErrorCode.CANCELLED)
    } catch (e: java.io.IOException) {
        StorageResult.Failure(IoErrors.map(e), e.javaClass.simpleName)
    } catch (e: IllegalStateException) {
        StorageResult.Failure(ErrorCode.UNAVAILABLE, e.javaClass.simpleName)
    }

    fun list(dir: NodeRef, cancel: CancellationSignal?): StorageResult<List<Entry>> = guard {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dir.id)
        val out = ArrayList<Entry>()
        val c = resolver.query(uri, PROJECTION, null, null, null, cancel)
            ?: return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "null cursor")
        val seen = hashSetOf(dir.id, rootDocId)
        c.use {
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "loading")
            }
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                if (id.isNotEmpty() && seen.add(id)) out += entryFrom(it, dir)
            }
        }
        StorageResult.Ok(out)
    }

    override fun list(dir: NodeRef): StorageResult<List<Entry>> = list(dir, null)

    override fun stat(ref: NodeRef): StorageResult<Entry> = guard {
        val c = resolver.query(docUri(ref.id), PROJECTION, null, null, null)
            ?: return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "null cursor")
        c.use {
            if (!it.moveToFirst()) StorageResult.Failure(ErrorCode.NOT_FOUND)
            else StorageResult.Ok(entryFrom(it, null))
        }
    }

    override fun findChild(dir: NodeRef, name: String): StorageResult<Entry?> = when (val r = list(dir)) {
        is StorageResult.Ok -> StorageResult.Ok(
            r.value.firstOrNull { it.name == name } ?: r.value.firstOrNull { it.name.equals(name, ignoreCase = true) },
        )
        is StorageResult.Failure -> r
        is StorageResult.Unsupported -> r
    }

    override fun openRead(ref: NodeRef): StorageResult<InputStream> = guard {
        val s = resolver.openInputStream(docUri(ref.id))
            ?: return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "null stream")
        StorageResult.Ok(s)
    }

    override fun createExclusive(parent: NodeRef, name: String, mime: String?, directory: Boolean, assumeAbsent: Boolean): StorageResult<Entry> = guard {
        // Re-check right before creating; the provider may still rename on a race, in which case the
        // returned (actual) name is what we report.
        if (!assumeAbsent) when (val existing = findChild(parent, name)) {
            is StorageResult.Ok -> if (existing.value != null) return@guard StorageResult.Failure(ErrorCode.ALREADY_EXISTS, name)
            is StorageResult.Failure -> return@guard existing
            is StorageResult.Unsupported -> return@guard existing
        }
        val type = if (directory) Document.MIME_TYPE_DIR else (mime ?: "application/octet-stream")
        val created = DocumentsContract.createDocument(resolver, docUri(parent.id), type, name)
            ?: return@guard StorageResult.Failure(ErrorCode.IO, "create returned null")
        stat(ref(DocumentsContract.getDocumentId(created))).let { s ->
            if (s is StorageResult.Ok) StorageResult.Ok(s.value.copy(parent = parent)) else s
        }
    }

    override fun openWrite(ref: NodeRef): StorageResult<OutputStream> = guard {
        val s = resolver.openOutputStream(docUri(ref.id), "w")
            ?: return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "null stream")
        StorageResult.Ok(s)
    }

    override fun openChannel(ref: NodeRef): StorageResult<FileChannel> = guard {
        val pfd = resolver.openFileDescriptor(docUri(ref.id), "r")
            ?: return@guard StorageResult.Failure(ErrorCode.UNAVAILABLE, "null descriptor")
        StorageResult.Ok(ParcelFileDescriptor.AutoCloseInputStream(pfd).channel)
    }

    override fun sync(ref: NodeRef): StorageResult<Unit> = guard {
        val pfd = resolver.openFileDescriptor(docUri(ref.id), "rw") ?: return@guard StorageResult.Unsupported("sync")
        pfd.use {
            // A provider that hands out a pipe (cloud storage) has nothing to flush here.
            try { it.fileDescriptor.sync() } catch (e: SyncFailedException) {
                return@guard if (it.statSize < 0) StorageResult.Unsupported("sync") else StorageResult.Failure(ErrorCode.IO, "sync")
            }
        }
        StorageResult.Ok(Unit)
    }

    override fun rename(ref: NodeRef, newName: String): StorageResult<Entry> = guard {
        val newUri = DocumentsContract.renameDocument(resolver, docUri(ref.id), newName)
        val id = newUri?.let { DocumentsContract.getDocumentId(it) } ?: ref.id
        stat(ref(id))
    }

    override fun move(ref: NodeRef, newParent: NodeRef): StorageResult<Entry> = guard {
        if (newParent.sourceId != sourceId) return@guard StorageResult.Unsupported("cross-source move")
        val st = stat(ref)
        if (st !is StorageResult.Ok) return@guard st
        if (!st.value.caps.canMove) return@guard StorageResult.Unsupported("provider move")
        val anc = ancestors(ref) ?: return@guard StorageResult.Unsupported("unknown parent")
        val parentId = anc.getOrNull(1)?.id ?: return@guard StorageResult.Unsupported("root")
        val moved = DocumentsContract.moveDocument(resolver, docUri(ref.id), docUri(parentId), docUri(newParent.id))
            ?: return@guard StorageResult.Failure(ErrorCode.IO, "move returned null")
        stat(ref(DocumentsContract.getDocumentId(moved)))
    }

    override fun delete(ref: NodeRef): StorageResult<Unit> = guard {
        if (DocumentsContract.deleteDocument(resolver, docUri(ref.id))) StorageResult.Ok(Unit)
        else StorageResult.Failure(ErrorCode.IO, "delete returned false")
    }

    override fun freeSpace(ref: NodeRef): Long? = try {
        val authority = treeUri.authority ?: return null
        resolver.query(DocumentsContract.buildRootsUri(authority), arrayOf(Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES), null, null, null)?.use { c ->
            var best: Long? = null
            var bestLen = -1
            while (c.moveToNext()) {
                val rootDoc = c.getString(0) ?: continue
                if (c.isNull(1)) continue
                if (rootDocId.startsWith(rootDoc) && rootDoc.length > bestLen) {
                    bestLen = rootDoc.length
                    best = c.getLong(1)
                }
            }
            best
        }
    } catch (e: Exception) {
        null
    }

    override fun ancestors(ref: NodeRef): List<NodeRef>? = try {
        if (ref.id == rootDocId) listOf(ref)
        else DocumentsContract.findDocumentPath(resolver, docUri(ref.id))?.path
            ?.takeIf { it.isNotEmpty() && it.last() == ref.id }
            ?.reversed()?.map { ref(it) }
    } catch (e: Exception) {
        null
    }

    companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
