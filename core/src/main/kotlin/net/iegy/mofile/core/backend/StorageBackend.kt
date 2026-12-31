package net.iegy.mofile.core.backend

import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel

enum class ErrorCode {
    NOT_FOUND, ACCESS_DENIED, NO_SPACE, ALREADY_EXISTS, IO, INVALID_NAME, CANCELLED,
    UNAVAILABLE, SOURCE_CHANGED, VERIFY_FAILED, TARGET_INSIDE_SOURCE, TOO_LARGE,
    /** The archive is locked and the password is missing or wrong. */
    PASSWORD,
    /** One of the files of a multi-part archive is not beside the others. */
    PART_MISSING, UNKNOWN,
}

/** Typed result: success, explicit Unsupported, or a failure with a code. Never an implicit success. */
sealed interface StorageResult<out T> {
    data class Ok<T>(val value: T) : StorageResult<T>
    data class Unsupported(val operation: String) : StorageResult<Nothing>
    data class Failure(val code: ErrorCode, val message: String? = null) : StorageResult<Nothing>
}

inline fun <T, R> StorageResult<T>.map(f: (T) -> R): StorageResult<R> = when (this) {
    is StorageResult.Ok -> StorageResult.Ok(f(value))
    is StorageResult.Unsupported -> this
    is StorageResult.Failure -> this
}

fun <T> StorageResult<T>.getOrNull(): T? = (this as? StorageResult.Ok)?.value

interface StorageBackend {
    fun list(dir: NodeRef): StorageResult<List<Entry>>
    fun stat(ref: NodeRef): StorageResult<Entry>
    fun findChild(dir: NodeRef, name: String): StorageResult<Entry?>
    fun openRead(ref: NodeRef): StorageResult<InputStream>
    /**
     * Creates a new child. Fails with ALREADY_EXISTS rather than reusing or renaming silently.
     * [assumeAbsent] skips the pre-listing when the caller guarantees a unique name (engine temp names);
     * the provider-returned entry (actual name) is always what the caller must use.
     */
    fun createExclusive(parent: NodeRef, name: String, mime: String?, directory: Boolean, assumeAbsent: Boolean = false): StorageResult<Entry>
    /** Opens a freshly created (empty) document for writing. Never truncates an existing user file implicitly. */
    fun openWrite(ref: NodeRef): StorageResult<OutputStream>
    /** Forces written bytes onto the storage itself. Unsupported when the provider offers no way to do it. */
    fun sync(ref: NodeRef): StorageResult<Unit> = StorageResult.Unsupported("sync")
    /** Sets the modified date. Unsupported for document providers, which have no such call. */
    fun setModified(ref: NodeRef, millis: Long): StorageResult<Unit> = StorageResult.Unsupported("setModified")
    /** Random-access read (to jump to the end of an archive). Unsupported when the provider only streams. */
    fun openChannel(ref: NodeRef): StorageResult<FileChannel> = StorageResult.Unsupported("openChannel")
    fun rename(ref: NodeRef, newName: String): StorageResult<Entry>
    /** Atomic move within the same source when semantics are known; otherwise Unsupported. */
    fun move(ref: NodeRef, newParent: NodeRef): StorageResult<Entry>
    fun delete(ref: NodeRef): StorageResult<Unit>
    /** Move cleanup must never recursively remove new children that arrived after the listing. */
    fun deleteEmptyDirectory(ref: NodeRef): StorageResult<Unit> = StorageResult.Unsupported("empty directory removal")
    /** Free bytes of the volume holding ref, or null if unknown. */
    fun freeSpace(ref: NodeRef): Long?
    /** Ancestor chain from the node up to the source root (node first). Null if unknown. */
    fun ancestors(ref: NodeRef): List<NodeRef>?
}
