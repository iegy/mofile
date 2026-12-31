package net.iegy.mofile.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.webkit.MimeTypeMap
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.media.Cue
import net.iegy.mofile.core.media.Subtitles
import net.iegy.mofile.core.media.TextDecoding
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.util.Hashing
import net.iegy.mofile.core.util.TextEdit
import net.iegy.mofile.storage.engine.OperationEngine
import net.iegy.mofile.storage.repo.SourceRepository
import net.iegy.mofile.util.ShareProvider
import java.io.File

/** Single-item actions used by the browser: list, create, rename, open, share, hash, preview. */
class FileActions(
    private val context: Context,
    private val sources: SourceRepository,
    private val engine: OperationEngine,
    private val vault: VaultControl,
) {
    /** The content of a file, wherever it is: a folder, a document provider or the vault. */
    private suspend fun open(ref: NodeRef): java.io.InputStream? {
        if (VaultControl.isVault(ref)) return vault.stream(ref)
        val s = sources.get(ref.sourceId) ?: return null
        return (sources.backend(s).openRead(ref) as? StorageResult.Ok)?.value
    }
    private fun vaultUri(e: Entry): Uri? = vault.item(e.ref)?.let { vault.uri(it, mimeOf(e)) }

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
        ?: FileNames.guessMime(e.name)
        ?: FileNames.extension(e.name)?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } // the system knows far more types
        ?: "application/octet-stream"

    /** A readable content URI: the SAF document URI, or a private read-only token for local files. Never a file:// URI. */
    suspend fun contentUri(e: Entry): Uri? = io {
        if (VaultControl.isVault(e.ref)) { vault.lend(); return@io vaultUri(e) }
        val s = sources.get(e.ref.sourceId) ?: return@io null
        if (sources.checkAccess(s) != AccessState.GRANTED || sources.backend(s).stat(e.ref) !is StorageResult.Ok) return@io null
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
        val input = open(ref) ?: return@io null
        input.use { Hashing.sha256(it, cancelled) }
    }

    /** Bounded text preview; reads at most [maxBytes] and reports whether more exists. */
    suspend fun textPreview(ref: NodeRef, maxBytes: Int = 256 * 1024): Pair<String, Boolean>? = io {
        val input = open(ref) ?: return@io null
        input.use { ins ->
            val buf = ByteArray(maxBytes + 1)
            var n = 0
            while (n < buf.size) {
                val r = ins.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            val more = n > maxBytes
            TextDecoding.decode(buf.copyOf(minOf(n, maxBytes))) to more
        }
    }

    /** Lines of the subtitle file next to a video, or nothing. */
    suspend fun subtitles(video: Entry): List<Cue> = io {
        val around = (video.parent?.let { list(it) } as? StorageResult.Ok)?.value ?: return@io emptyList()
        val name = Subtitles.fileFor(video.name, around.filter { !it.isDirectory }.map { it.name }) ?: return@io emptyList()
        textPreview(around.first { it.name == name }.ref, 2 * 1024 * 1024)?.let { Subtitles.parse(it.first) } ?: emptyList()
    }

    /** Size, length, date and camera, as far as the file itself says. */
    suspend fun mediaFacts(e: Entry): MediaFacts = io {
        val model = imageModel(e) ?: return@io MediaFacts()
        val uri = if (model is File) Uri.fromFile(model) else model as Uri
        runCatching {
            when (FileNames.category(e.name, e.mime, e.isDirectory)) {
                Category.IMAGE -> {
                    val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, size) }
                    val exif = runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
                    val turned = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) in 5..8
                    val (w, h) = if (turned) size.outHeight to size.outWidth else size.outWidth to size.outHeight
                    MediaFacts(
                        dimensions = if (w > 0 && h > 0) "\u200E$w × $h" else null,
                        taken = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { Regex("^(\\d{4}):(\\d{2}):").replace(it, "$1-$2-") }?.let { "\u200E$it" },
                        camera = listOfNotNull(exif?.getAttribute(ExifInterface.TAG_MAKE), exif?.getAttribute(ExifInterface.TAG_MODEL)).joinToString(" ").trim().ifEmpty { null },
                    )
                }
                Category.VIDEO, Category.AUDIO -> {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(context, uri)
                        fun num(k: Int) = r.extractMetadata(k)?.toLongOrNull()
                        val turned = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in setOf(90L, 270L)
                        val w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        MediaFacts(if (w != null && h != null) "\u200E" + (if (turned) "$h × $w" else "$w × $h") else null, num(MediaMetadataRetriever.METADATA_KEY_DURATION))
                    } finally { r.release() }
                }
                else -> MediaFacts()
            }
        }.getOrDefault(MediaFacts())
    }

    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray? = input.use {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            if (n == 0 || out.size() + n > limit) return null
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    /** Only allow small, strictly decoded UTF-8 files into the editor. */
    suspend fun loadForEdit(ref: NodeRef, maxBytes: Int = EDIT_MAX_BYTES): EditLoad = io {
        val s = sources.get(ref.sourceId) ?: return@io EditLoad.Failed
        val b = sources.backend(s)
        val st = (b.stat(ref) as? StorageResult.Ok)?.value ?: return@io EditLoad.Failed
        if ((st.size ?: 0L) > maxBytes) return@io EditLoad.TooBig
        val input = (b.openRead(ref) as? StorageResult.Ok)?.value ?: return@io EditLoad.Failed
        val bytes = try { readBounded(input, maxBytes) } catch (_: Exception) { return@io EditLoad.Failed }
            ?: return@io EditLoad.TooBig
        val text = TextEdit.decode(bytes) ?: return@io EditLoad.NotText
        EditLoad.Ok(text.first, text.second, st.modified)
    }

    /** Serialize with file operations. Never truncate a local original if the atomic swap is unavailable. */
    suspend fun saveText(
        ref: NodeRef, text: String, bom: Boolean, openedModified: Long?, force: Boolean = false,
        openedText: String? = null,
    ): SaveOutcome = engine.exclusive {
        val s = sources.get(ref.sourceId) ?: return@exclusive SaveOutcome.FAILED
        if (sources.checkAccess(s) != AccessState.GRANTED || !sources.canWrite(s)) return@exclusive SaveOutcome.FAILED
        val b = sources.backend(s)
        val st = (b.stat(ref) as? StorageResult.Ok)?.value ?: return@exclusive SaveOutcome.FAILED
        if (!force && openedModified != null && st.modified != null && st.modified != openedModified) return@exclusive SaveOutcome.CHANGED
        val bytes = TextEdit.encode(text, bom)
        if (bytes.size > EDIT_MAX_BYTES || st.isDirectory) return@exclusive SaveOutcome.FAILED
        try {
            val input = (b.openRead(ref) as? StorageResult.Ok)?.value ?: return@exclusive SaveOutcome.FAILED
            val old = readBounded(input, EDIT_MAX_BYTES) ?: return@exclusive SaveOutcome.FAILED
            if (!force && openedText != null && !TextEdit.encode(openedText, bom).contentEquals(old)) {
                return@exclusive SaveOutcome.CHANGED
            }
            when (s.kind) {
                SourceKind.LOCAL_FS -> {
                    val f = File(ref.id)
                    val tmp = File.createTempFile(".mofile-edit-", ".tmp", f.parentFile)
                    try {
                        java.io.FileOutputStream(tmp).use { o -> o.write(bytes); o.fd.sync() }
                        java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    } finally { tmp.delete() }
                }
                SourceKind.SAF_TREE -> {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(s.grant), ref.id)
                    fun write(data: ByteArray) {
                        (context.contentResolver.openOutputStream(uri, "wt") ?: error("no stream")).use { it.write(data) }
                    }
                    try {
                        write(bytes)
                        val check = context.contentResolver.openInputStream(uri) ?: error("cannot verify")
                        check(bytes.contentEquals(readBounded(check, EDIT_MAX_BYTES)))
                    } catch (e: Exception) {
                        runCatching { write(old) }
                        throw e
                    }
                }
            }
            SaveOutcome.SAVED
        } catch (_: Exception) {
            SaveOutcome.FAILED
        }
    }

    suspend fun modifiedOf(ref: NodeRef): Long? = io {
        val s = sources.get(ref.sourceId) ?: return@io null
        (sources.backend(s).stat(ref) as? StorageResult.Ok)?.value?.modified
    }

    /** Model for image loading: a File for local items (fast), otherwise the document URI. */
    suspend fun imageModel(e: Entry): Any? = io {
        if (VaultControl.isVault(e.ref)) return@io vaultUri(e)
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

data class MediaFacts(val dimensions: String? = null, val duration: Long? = null, val taken: String? = null, val camera: String? = null)

const val EDIT_MAX_BYTES = 512 * 1024

sealed interface EditLoad {
    data class Ok(val text: String, val bom: Boolean, val modified: Long?) : EditLoad
    data object TooBig : EditLoad
    data object NotText : EditLoad
    data object Failed : EditLoad
}

enum class SaveOutcome { SAVED, CHANGED, FAILED }

