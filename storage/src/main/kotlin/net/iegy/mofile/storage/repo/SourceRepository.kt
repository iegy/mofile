package net.iegy.mofile.storage.repo

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.storage.backend.LocalBackend
import net.iegy.mofile.storage.backend.SafBackend
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.db.SourceEntity
import net.iegy.mofile.storage.engine.SourceAccess
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the list of granted sources and their backends.
 * Access is re-checked before writes and on resume; on revocation the scope's derived data
 * (index rows, destination history) is wiped and only a minimal record is kept to offer re-linking.
 */
class SourceRepository(
    private val resolver: ContentResolver,
    private val db: MoFileDatabase,
    /** true when the full flavor currently holds all-files access (or legacy storage permission on API 26-29). */
    private val localAccessGranted: () -> Boolean,
    private val onScopeWiped: suspend (sourceId: String) -> Unit = {},
) : SourceAccess {
    private val backends = ConcurrentHashMap<String, StorageBackend>()

    override suspend fun source(id: String): Source? = get(id)
    override fun backendFor(source: Source): StorageBackend = backend(source)
    override suspend fun accessOf(source: Source): AccessState = checkAccess(source)
    override fun writable(source: Source): Boolean = canWrite(source)

    val sources: Flow<List<Source>> = db.sources().observeAll().map { list -> visibleSources(list) }

    // Older installs can have multiple ids for one grant. Keep old ids resolvable for trash,
    // basket and history, but expose the same deterministic representative as register().
    private fun visibleSources(rows: List<SourceEntity>) = rows.distinctBy { it.grant }.map { it.toModel() }

    suspend fun all(): List<Source> = visibleSources(db.sources().all())

    suspend fun get(id: String): Source? = db.sources().get(id)?.toModel()

    fun backend(source: Source): StorageBackend = backends.getOrPut(source.id) {
        when (source.kind) {
            SourceKind.SAF_TREE -> SafBackend(resolver, source.id, Uri.parse(source.grant))
            SourceKind.LOCAL_FS -> LocalBackend(source.id, source.grant)
        }
    }

    suspend fun backend(sourceId: String): StorageBackend? = get(sourceId)?.let { backend(it) }

    /** Persist a tree grant returned by ACTION_OPEN_DOCUMENT_TREE. Only flags actually granted are kept. */
    suspend fun addTree(uri: Uri, grantedFlags: Int): StorageResult<Source> = withContext(Dispatchers.IO) {
        val flags = grantedFlags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return@withContext StorageResult.Failure(ErrorCode.ACCESS_DENIED, "no read grant")
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            return@withContext StorageResult.Failure(ErrorCode.ACCESS_DENIED, "not persistable")
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val probe = SafBackend(resolver, id, uri)
        val label = when (val st = probe.stat(net.iegy.mofile.core.model.NodeRef(id, probe.rootDocId))) {
            is StorageResult.Ok -> st.value.name
            else -> uri.lastPathSegment ?: "Folder"
        }
        val entity = SourceEntity(
            id = id, kind = SourceKind.SAF_TREE.name, label = label, grant = uri.toString(),
            rootId = probe.rootDocId, accessState = AccessState.GRANTED.name, lastChecked = now,
            createdAt = now,
        )
        val registered = db.sources().register(entity)
        backends.remove(registered.id)
        StorageResult.Ok(registered.toModel())
    }

    /** Register the shared-storage root for the full flavor. Idempotent. */
    suspend fun ensureLocalRoot(rootPath: String, label: String): Source? = withContext(Dispatchers.IO) {
        if (!localAccessGranted()) return@withContext null
        val now = System.currentTimeMillis()
        val entity = SourceEntity(
            id = "local-" + UUID.randomUUID(),
            kind = SourceKind.LOCAL_FS.name, label = label, grant = rootPath, rootId = File(rootPath).absolutePath,
            accessState = AccessState.GRANTED.name, lastChecked = now, createdAt = now,
        )
        db.sources().register(entity).toModel()
    }

    /** Re-check every source. Returns sources whose state changed. */
    suspend fun refreshAccess(): List<Source> = withContext(Dispatchers.IO) {
        val changed = ArrayList<Source>()
        for (s in db.sources().all().map { it.toModel() }) {
            val state = checkAccess(s)
            if (state != s.accessState) {
                db.sources().setState(s.id, state.name, System.currentTimeMillis())
                backends.remove(s.id)
                if (state == AccessState.REVOKED) wipeScope(s.id)
                changed += s.copy(accessState = state)
            }
        }
        changed
    }

    /** Check one source right before a write. */
    suspend fun checkAccess(s: Source): AccessState = withContext(Dispatchers.IO) {
        when (s.kind) {
            SourceKind.SAF_TREE -> {
                val uri = Uri.parse(s.grant)
                val persisted = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                if (!persisted) return@withContext AccessState.REVOKED
                val b = SafBackend(resolver, s.id, uri)
                when (val r = b.stat(s.rootRef)) {
                    is StorageResult.Ok -> AccessState.GRANTED
                    is StorageResult.Failure -> if (r.code == ErrorCode.ACCESS_DENIED) AccessState.REVOKED else AccessState.UNAVAILABLE
                    is StorageResult.Unsupported -> AccessState.UNAVAILABLE
                }
            }
            SourceKind.LOCAL_FS -> when {
                !localAccessGranted() -> AccessState.REVOKED
                !File(s.grant).canRead() -> AccessState.UNAVAILABLE
                else -> AccessState.GRANTED
            }
        }
    }

    fun canWrite(s: Source): Boolean = when (s.kind) {
        SourceKind.SAF_TREE -> resolver.persistedUriPermissions.any { it.uri.toString() == s.grant && it.isWritePermission }
        SourceKind.LOCAL_FS -> localAccessGranted()
    }

    /** User removes a source: release the grant and wipe derived data. Files are never touched. */
    suspend fun remove(sourceId: String) = withContext(Dispatchers.IO) {
        val s = get(sourceId) ?: return@withContext
        if (s.kind == SourceKind.SAF_TREE) {
            try {
                resolver.releasePersistableUriPermission(
                    Uri.parse(s.grant),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
            }
        }
        for (row in db.sources().all().filter { it.grant == s.grant }) {
            db.sources().delete(row.id)
            wipeScope(row.id)
            db.basket().deleteForSource(row.id)
            db.destinations().unpinSource(row.id)
            backends.remove(row.id)
        }
    }

    private suspend fun wipeScope(sourceId: String) {
        db.index().deleteSource(sourceId)
        db.destinations().deleteForSource("$sourceId|")
        db.basket().items().filter { it.sourceId == sourceId }.forEach {
            db.basket().setState(it.refKey, "UNAVAILABLE", it.collectionId)
        }
        onScopeWiped(sourceId)
    }

    companion object {
        fun isTreeUri(uri: Uri): Boolean = try {
            DocumentsContract.getTreeDocumentId(uri).isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }
}

fun SourceEntity.toModel() = Source(
    id = id, kind = SourceKind.valueOf(kind), label = label, grant = grant, rootId = rootId,
    accessState = AccessState.valueOf(accessState), lastChecked = lastChecked,
)
