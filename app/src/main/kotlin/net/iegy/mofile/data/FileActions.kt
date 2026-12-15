package net.iegy.mofile.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.util.Hashing
import net.iegy.mofile.storage.engine.OperationEngine
import net.iegy.mofile.storage.repo.SourceRepository
import net.iegy.mofile.util.ShareProvider
import java.io.File

/** Single-item actions used by the browser: list, create, rename, open, share, hash, preview. */
class FileActions(
    private val context: Context,
    private val sources: SourceRepository,
    private val engine: OperationEngine,
) {
    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    suspend fun source(ref: NodeRef): Source? = sources.get(ref.sourceId)

    suspend fun list(ref: NodeRef): StorageResult<List<Entry>> = io {
        val s = sources.get(ref.sourceId) ?: return@io StorageResult.Failure(ErrorCode.NOT_FOUND)
        if (s.accessState == AccessState.REVOKED) return@io StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        sources.backend(s).list(ref)
    }

    suspend fun stat(ref: NodeRef): StorageResult<Entry> = io {
        val s = sources.get(ref.sourceId) ?: return@io StorageResult.Failure(ErrorCode.NOT_FOUND)
        sources.backend(s).stat(ref)
    }

    /** Path labels from the source root down to [ref] (root label first). */
    suspend fun breadcrumb(ref: NodeRef): List<Pair<NodeRef, String>> = io {
        val s = sources.get(ref.sourceId) ?: return@io emptyList()
        val b = sources.backend(s)
        val chain = b.ancestors(ref)?.reversed() ?: listOf(ref)
        chain.map { r ->
            val label = when {
                r.id == s.rootId -> s.label
                s.kind == SourceKind.LOCAL_FS -> java.io.File(r.id).name // the path already holds the name: no stat per level
                else -> (b.stat(r) as? StorageResult.Ok)?.value?.name ?: r.id
            }
            r to label
        }
    }

    /** Validation message key or null; also rejects an existing name (case-insensitive) to never overwrite. */
    suspend fun nameProblem(parent: NodeRef, name: String, except: NodeRef? = null): String? = io {
        FileNames.validate(name)?.let { return@io it }
        val s = sources.get(parent.sourceId) ?: return@io "unavailable"
        val b = sources.backend(s)
        // Changing only the letter case of the item being renamed is never a clash with itself.
        if (except != null) {
            val own = (b.stat(except) as? StorageResult.Ok)?.value?.name
            if (own != null && own.equals(name, ignoreCase = true)) return@io null
        }
        // One lookup instead of listing (and stat-ing) the whole folder on every check.
        val found = (b.findChild(parent, name) as? StorageResult.Ok)?.value ?: return@io null
        if (found.ref != except) "exists" else null
    }

    suspend fun createFolder(parent: NodeRef, name: String): StorageResult<Entry> = engine.exclusive {
        val s = sources.get(parent.sourceId) ?: return@exclusive StorageResult.Failure(ErrorCode.NOT_FOUND)
        if (sources.checkAccess(s) != AccessState.GRANTED) return@exclusive StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        sources.backend(s).createExclusive(parent, name.trim(), null, directory = true)
    }

    suspend fun rename(ref: NodeRef, newName: String): StorageResult<Entry> = engine.exclusive {
        val s = sources.get(ref.sourceId) ?: return@exclusive StorageResult.Failure(ErrorCode.NOT_FOUND)
        if (sources.checkAccess(s) != AccessState.GRANTED) return@exclusive StorageResult.Failure(ErrorCode.ACCESS_DENIED)
        sources.backend(s).rename(ref, newName.trim())
    }

    fun mimeOf(e: Entry): String = e.mime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
        ?: FileNames.guessMime(e.name) ?: "application/octet-stream"

    /** A readable content URI: the SAF document URI, or a private read-only token for local files. Never a file:// URI. */
    suspend fun contentUri(e: Entry): Uri? = io {
        val s = sources.get(e.ref.sourceId) ?: return@io null
        when (s.kind) {
            SourceKind.SAF_TREE -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(s.grant), e.ref.id)
            SourceKind.LOCAL_FS -> {
                val f = File(e.ref.id)
                if (!f.isFile) null else ShareProvider.uriFor(context, f, e.name, mimeOf(e))
            }
        }
    }

    fun openIntent(e: Entry, uri: Uri): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeOf(e))
            clipData = ClipData.newRawUri(e.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    fun shareIntent(items: List<Pair<Entry, Uri>>): Intent {
        val mimes = items.map { mimeOf(it.first) }.distinct()
        val type = when {
            mimes.size == 1 -> mimes.first()
            mimes.map { it.substringBefore('/') }.distinct().size == 1 -> mimes.first().substringBefore('/') + "/*"
            else -> "*/*"
        }
        val clip = ClipData.newRawUri(items.first().first.name, items.first().second)
        items.drop(1).forEach { clip.addItem(ClipData.Item(it.second)) }
        val i = if (items.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, items.first().second)
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.second }))
        }
        return i.apply {
            this.type = type
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun sha256(ref: NodeRef, cancelled: () -> Boolean): String? = io {
        val s = sources.get(ref.sourceId) ?: return@io null
        val input = (sources.backend(s).openRead(ref) as? StorageResult.Ok)?.value ?: return@io null
        input.use { Hashing.sha256(it, cancelled) }
    }

    /** Bounded text preview; reads at most [maxBytes] and reports whether more exists. */
    suspend fun textPreview(ref: NodeRef, maxBytes: Int = 256 * 1024): Pair<String, Boolean>? = io {
        val s = sources.get(ref.sourceId) ?: return@io null
        val input = (sources.backend(s).openRead(ref) as? StorageResult.Ok)?.value ?: return@io null
        input.use { ins ->
            val buf = ByteArray(maxBytes + 1)
            var n = 0
            while (n < buf.size) {
                val r = ins.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            val more = n > maxBytes
            String(buf, 0, minOf(n, maxBytes), Charsets.UTF_8) to more
        }
    }

    /** Model for image loading: a File for local items (fast), otherwise the document URI. */
    suspend fun imageModel(e: Entry): Any? = io {
        val s = sources.get(e.ref.sourceId) ?: return@io null
        when (s.kind) {
            SourceKind.LOCAL_FS -> File(e.ref.id)
            SourceKind.SAF_TREE -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(s.grant), e.ref.id)
        }
    }

    fun imageModelSync(s: Source?, e: Entry): Any? = when (s?.kind) {
        SourceKind.LOCAL_FS -> File(e.ref.id)
        SourceKind.SAF_TREE -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(s.grant), e.ref.id)
        null -> null
    }
}
