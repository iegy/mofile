package net.iegy.mofile.util

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import net.iegy.mofile.MoFileApp
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only provider for files that MoFile reaches through all-files access (full flavor).
 * Each shared file gets an opaque random token valid for this process only; no path or storage root is
 * ever exposed, and nothing can be written. SAF items are shared with their own document URIs instead.
 * Files in the vault are decrypted as they are read, and their tokens die when it locks.
 */
class ShareProvider : ContentProvider() {
    /** Exactly one of [file] and [vaultId] is set. */
    private data class Shared(val file: File?, val vaultId: String?, val name: String, val size: Long, val mime: String)

    override fun onCreate(): Boolean = true

    private fun lookup(uri: Uri): Shared {
        val token = uri.pathSegments.firstOrNull() ?: throw FileNotFoundException()
        val s = tokens[token] ?: throw FileNotFoundException()
        if (s.file != null && !s.file.isFile) throw FileNotFoundException()
        return s
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        val s = lookup(uri)
        if (s.file != null) return ParcelFileDescriptor.open(s.file, ParcelFileDescriptor.MODE_READ_ONLY)
        val app = requireNotNull(context).applicationContext as MoFileApp
        return app.container.vault.descriptor(requireNotNull(s.vaultId)) ?: throw FileNotFoundException()
    }

    override fun getType(uri: Uri): String? = runCatching { lookup(uri).mime }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val s = lookup(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols, 1)
        c.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> s.name
                OpenableColumns.SIZE -> s.file?.length() ?: s.size
                else -> null
            }
        })
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        private val tokens = ConcurrentHashMap<String, Shared>()

        fun authority(context: Context) = context.packageName + ".share"

        fun uriFor(context: Context, file: File, name: String, mime: String) = add(context, Shared(file, null, name, 0, mime))
        fun uriForVault(context: Context, id: String, name: String, size: Long, mime: String) = add(context, Shared(null, id, name, size, mime))
        fun revokeVault() { tokens.values.removeAll { it.vaultId != null } }

        private fun add(context: Context, s: Shared): Uri {
            val token = UUID.randomUUID().toString()
            tokens[token] = s
            return Uri.Builder().scheme("content").authority(authority(context)).appendPath(token).appendPath(s.name).build()
        }
    }
}
