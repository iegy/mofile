package net.iegy.mofile.storage.engine

import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.core.ops.StateMachine
import net.iegy.mofile.storage.vault.Vault
import net.iegy.mofile.storage.db.OperationDao
import net.iegy.mofile.storage.db.OperationEntity
import net.iegy.mofile.storage.db.OperationItemEntity
import net.iegy.mofile.storage.db.TrashDao
import net.iegy.mofile.storage.db.TrashRecordEntity
import java.util.UUID

enum class TrashOutcome { TRASHED, NOT_RECOVERABLE, FAILED }

data class TrashResult(val ref: NodeRef, val name: String, val outcome: TrashOutcome, val recordId: String?, val code: ErrorCode? = null)

enum class RestoreOutcome { RESTORED, NEEDS_DESTINATION, DESTINATION_OTHER_SOURCE, MISSING, FAILED }

data class RestoreResult(val recordId: String, val outcome: RestoreOutcome, val finalName: String? = null, val finalKey: String? = null, val code: ErrorCode? = null)

/**
 * MoFile's own recoverable trash (spec §5 "السلة"): a declared hidden folder `.MoFileTrash` at the root of the
 * same source, reached only by an atomic provider/filesystem move, with a JSON sidecar per item so records can
 * be re-imported after reinstall. Nothing is ever converted into a permanent delete: an item that cannot be moved
 * atomically is reported NOT_RECOVERABLE and left untouched.
 */
class TrashManager(
    private val sources: SourceAccess,
    private val trash: TrashDao,
    private val ops: OperationDao?,
    private val engine: OperationEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private suspend fun granted(ref: NodeRef): Pair<Source, StorageBackend>? {
        val s = sources.source(ref.sourceId) ?: return null
        if (sources.accessOf(s) != AccessState.GRANTED) return null
        return s to sources.backendFor(s)
    }

    /** Best-effort split before asking the user (T12): what can go to MoFile trash and what could only be deleted permanently. */
    suspend fun classify(refs: List<NodeRef>): Pair<List<NodeRef>, List<NodeRef>> = engine.exclusive {
        val ok = ArrayList<NodeRef>()
        val no = ArrayList<NodeRef>()
        for (r in refs) {
            val p = granted(r)
            val e = p?.second?.stat(r)?.let { (it as? StorageResult.Ok)?.value }
            val root = p?.first?.rootRef
            val inTrash = p?.second?.ancestors(r)?.any { a -> (p.second.stat(a) as? StorageResult.Ok)?.value?.name == TRASH_DIR } == true
            if (p == null || e == null || root == null || r.key() == root.key() || inTrash || !e.caps.canMove || !sources.writable(p.first)) no += r else ok += r
        }
        ok to no
    }

    private fun ensureTrashDir(b: StorageBackend, root: NodeRef): Entry? {
        val existing = (b.findChild(root, TRASH_DIR) as? StorageResult.Ok)?.value
        val dir = when {
            existing != null && existing.isDirectory && existing.name == TRASH_DIR -> existing
            existing != null -> return null // a file (or case variant) with our name: do not touch it
            else -> (b.createExclusive(root, TRASH_DIR, null, directory = true) as? StorageResult.Ok)?.value ?: return null
        }
        if ((b.findChild(dir.ref, ".nomedia") as? StorageResult.Ok)?.value == null) {
            b.createExclusive(dir.ref, ".nomedia", "application/octet-stream", directory = false)
        }
        return dir
    }

    suspend fun trash(refs: List<NodeRef>): List<TrashResult> = engine.exclusive {
        val results = ArrayList<TrashResult>()
        for (ref in refs) {
            val p = granted(ref)
            if (p == null) { results += TrashResult(ref, ref.id, TrashOutcome.FAILED, null, ErrorCode.ACCESS_DENIED); continue }
            val (source, b) = p
            val e = (b.stat(ref) as? StorageResult.Ok)?.value
            if (e == null) { results += TrashResult(ref, ref.id, TrashOutcome.FAILED, null, ErrorCode.NOT_FOUND); continue }
            if (ref.key() == source.rootRef.key()) { results += TrashResult(ref, e.name, TrashOutcome.NOT_RECOVERABLE, null); continue }
            val dir = ensureTrashDir(b, source.rootRef)
            if (dir == null) { results += TrashResult(ref, e.name, TrashOutcome.NOT_RECOVERABLE, null); continue }
            val anc = b.ancestors(ref)
            if (anc != null && anc.any { it.key() == dir.ref.key() }) { results += TrashResult(ref, e.name, TrashOutcome.NOT_RECOVERABLE, null); continue }
            val parentRef = anc?.getOrNull(1)
            val parentLabel = anc?.drop(1)?.reversed()?.mapNotNull {
                if (it.key() == source.rootRef.key()) source.label else (b.stat(it) as? StorageResult.Ok)?.value?.name
            }?.joinToString("/") ?: ""
            val id = UUID.randomUUID().toString()
            var rec = TrashRecordEntity(
                id = id, sourceId = source.id, originalParentKey = parentRef?.key() ?: "", originalParentLabel = parentLabel,
                originalName = e.name, trashedKey = "", mechanism = MECHANISM, trashedAt = clock(), expiresAt = null,
                size = e.size, isDir = e.isDirectory, state = STATE_MOVING,
            )
            trash.upsert(rec) // logged before the external effect
            when (val m = b.move(ref, dir.ref)) {
                is StorageResult.Ok -> {
                    var moved = m.value
                    val prefixed = trashedName(id, e.name)
                    (b.rename(moved.ref, prefixed) as? StorageResult.Ok)?.value?.let { moved = it }
                    rec = rec.copy(trashedKey = moved.ref.key(), state = STATE_TRASHED)
                    trash.upsert(rec)
                    // The Room record already owns the moved item. A full volume can prevent the
                    // optional reinstall sidecar from being written, without undoing the move.
                    runCatching { writeSidecar(b, dir.ref, rec, moved.name) }
                    results += TrashResult(ref, e.name, TrashOutcome.TRASHED, id)
                }
                is StorageResult.Unsupported -> {
                    trash.setState(id, STATE_ABANDONED)
                    results += TrashResult(ref, e.name, TrashOutcome.NOT_RECOVERABLE, null)
                }
                is StorageResult.Failure -> {
                    trash.setState(id, STATE_ABANDONED)
                    results += TrashResult(ref, e.name, TrashOutcome.FAILED, null, m.code)
                }
            }
        }
        log(OpKind.TRASH, results.map { Triple(it.ref.key(), it.name, if (it.outcome == TrashOutcome.TRASHED) ItemState.DONE else ItemState.FAILED) })
        results
    }

    private fun writeSidecar(b: StorageBackend, dir: NodeRef, r: TrashRecordEntity, storedName: String) {
        val name = r.id + SIDECAR_SUFFIX
        val json = MiniJson.write(
            linkedMapOf(
                "v" to 1, "id" to r.id, "sourceId" to r.sourceId, "originalParentKey" to r.originalParentKey,
                "originalParentLabel" to r.originalParentLabel, "originalName" to r.originalName,
                "trashedName" to storedName, "trashedAt" to r.trashedAt, "size" to r.size, "isDir" to r.isDir,
            ),
        )
        val f = (b.createExclusive(dir, name, "application/json", directory = false, assumeAbsent = true) as? StorageResult.Ok)?.value ?: return
        (b.openWrite(f.ref) as? StorageResult.Ok)?.value?.use { it.write(json.toByteArray()) }
    }

    private fun deleteSidecar(b: StorageBackend, root: NodeRef, id: String) {
        val dir = (b.findChild(root, TRASH_DIR) as? StorageResult.Ok)?.value ?: return
        val f = (b.findChild(dir.ref, id + SIDECAR_SUFFIX) as? StorageResult.Ok)?.value ?: return
        if (!f.isDirectory && f.name == id + SIDECAR_SUFFIX && validId(id)) b.delete(f.ref)
    }

    private fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    private fun inTrash(source: Source, b: StorageBackend, item: Entry): Boolean {
        val dir = (b.findChild(source.rootRef, TRASH_DIR) as? StorageResult.Ok)?.value ?: return false
        if (!dir.isDirectory || dir.name != TRASH_DIR) return false
        return (item.parent ?: b.ancestors(item.ref)?.getOrNull(1)) == dir.ref
    }

    suspend fun restore(recordId: String, alternative: NodeRef? = null): RestoreResult = engine.exclusive {
        val rec = trash.get(recordId) ?: return@exclusive RestoreResult(recordId, RestoreOutcome.MISSING)
        if (rec.state != STATE_TRASHED || !validId(recordId)) return@exclusive RestoreResult(recordId, RestoreOutcome.MISSING)
        val trashedRef = NodeRef.fromKey(rec.trashedKey) ?: return@exclusive RestoreResult(recordId, RestoreOutcome.MISSING)
        val p = granted(trashedRef) ?: return@exclusive RestoreResult(recordId, RestoreOutcome.FAILED, code = ErrorCode.ACCESS_DENIED)
        val (source, b) = p
        val item = (b.stat(trashedRef) as? StorageResult.Ok)?.value
        if (item == null) {
            trash.setState(recordId, STATE_MISSING)
            return@exclusive RestoreResult(recordId, RestoreOutcome.MISSING)
        }
        if (source.id != rec.sourceId || !inTrash(source, b, item) || item.isDirectory != rec.isDir) {
            return@exclusive RestoreResult(recordId, RestoreOutcome.FAILED, code = ErrorCode.SOURCE_CHANGED)
        }
        val dest: NodeRef = alternative ?: NodeRef.fromKey(rec.originalParentKey)
            ?.takeIf { (b.stat(it) as? StorageResult.Ok)?.value?.isDirectory == true }
            ?: return@exclusive RestoreResult(recordId, RestoreOutcome.NEEDS_DESTINATION)
        if (dest.sourceId != source.id) return@exclusive RestoreResult(recordId, RestoreOutcome.DESTINATION_OTHER_SOURCE)
        val destEntry = (b.stat(dest) as? StorageResult.Ok)?.value
        if (destEntry == null || !destEntry.isDirectory) return@exclusive RestoreResult(recordId, RestoreOutcome.NEEDS_DESTINATION)
        trash.setState(recordId, STATE_RESTORING)
        val moved = when (val m = b.move(trashedRef, dest)) {
            is StorageResult.Ok -> m.value
            is StorageResult.Failure -> { trash.setState(recordId, STATE_TRASHED); return@exclusive RestoreResult(recordId, RestoreOutcome.FAILED, code = m.code) }
            is StorageResult.Unsupported -> { trash.setState(recordId, STATE_TRASHED); return@exclusive RestoreResult(recordId, RestoreOutcome.FAILED, code = ErrorCode.UNAVAILABLE) }
        }
        trash.upsert(rec.copy(trashedKey = moved.ref.key(), state = STATE_RESTORING))
        // Keep both on a name clash (T10): never replace what is already there.
        val others = ((b.list(dest) as? StorageResult.Ok)?.value ?: emptyList())
            .filter { it.ref.key() != moved.ref.key() }.map { it.name.lowercase() }.toSet()
        val finalName = FileNames.keepBothName(rec.originalName) { it.lowercase() in others } ?: moved.name
        val finalEntry = if (finalName != moved.name) (b.rename(moved.ref, finalName) as? StorageResult.Ok)?.value ?: moved else moved
        trash.upsert(rec.copy(trashedKey = finalEntry.ref.key(), state = STATE_RESTORED))
        deleteSidecar(b, source.rootRef, rec.id)
        log(OpKind.RESTORE, listOf(Triple(rec.trashedKey, rec.originalName, ItemState.DONE)))
        RestoreResult(recordId, RestoreOutcome.RESTORED, finalEntry.name, finalEntry.ref.key())
    }

    /** Permanent delete of a trashed item (caller confirms with count, place and "cannot be undone"). */
    suspend fun deleteForever(recordIds: List<String>): Int = engine.exclusive {
        var n = 0
        val logged = ArrayList<Triple<String, String, ItemState>>()
        for (id in recordIds) {
            val rec = trash.get(id) ?: continue
            if (rec.state != STATE_TRASHED) continue
            val ref = NodeRef.fromKey(rec.trashedKey) ?: continue
            val p = granted(ref) ?: continue
            val e = (p.second.stat(ref) as? StorageResult.Ok)?.value
            // Only delete what is still directly inside MoFile's own trash folder and is still the same kind of item.
            if (e == null) { trash.setState(id, STATE_MISSING); continue }
            if (!validId(id) || rec.sourceId != p.first.id || e.isDirectory != rec.isDir || !inTrash(p.first, p.second, e)) {
                logged += Triple(rec.trashedKey, rec.originalName, ItemState.FAILED); continue
            }
            if (p.second.delete(ref) is StorageResult.Ok) {
                trash.setState(id, STATE_DELETED)
                deleteSidecar(p.second, p.first.rootRef, id)
                n++
                logged += Triple(rec.trashedKey, rec.originalName, ItemState.DONE)
            } else logged += Triple(rec.trashedKey, rec.originalName, ItemState.FAILED)
        }
        log(OpKind.DELETE_PERMANENT, logged)
        n
    }

    /** Permanent delete of items that cannot be trashed (separate, explicitly confirmed path). */
    suspend fun deleteNow(refs: List<NodeRef>): List<Pair<NodeRef, ErrorCode?>> = engine.exclusive {
        val out = ArrayList<Pair<NodeRef, ErrorCode?>>()
        val logged = ArrayList<Triple<String, String, ItemState>>()
        for (r in refs) {
            val p = granted(r)
            if (p == null) { out += r to ErrorCode.ACCESS_DENIED; continue }
            if (r.key() == p.first.rootRef.key()) { out += r to ErrorCode.ACCESS_DENIED; continue }
            val name = (p.second.stat(r) as? StorageResult.Ok)?.value?.name ?: r.id
            when (val d = p.second.delete(r)) {
                is StorageResult.Ok -> { out += r to null; logged += Triple(r.key(), name, ItemState.DONE) }
                is StorageResult.Failure -> { out += r to d.code; logged += Triple(r.key(), name, ItemState.FAILED) }
                is StorageResult.Unsupported -> { out += r to ErrorCode.UNAVAILABLE; logged += Triple(r.key(), name, ItemState.FAILED) }
            }
        }
        log(OpKind.DELETE_PERMANENT, logged)
        out
    }

    /**
     * The app died between moving a file into the trash folder and writing down where it went. The folder is hidden
     * from browsing, so without this the file would be gone for the person. Looks for it under both names it can have.
     */
    private suspend fun rescue(r: TrashRecordEntity, claimed: Set<String>) {
        val s = sources.source(r.sourceId) ?: return
        if (sources.accessOf(s) != AccessState.GRANTED) return // try again when the place is back
        val b = sources.backendFor(s)
        val dir = when (val d = b.findChild(s.rootRef, TRASH_DIR)) {
            is StorageResult.Ok -> d.value
            else -> return
        }
        val entries = if (dir == null) emptyList() else (b.list(dir.ref) as? StorageResult.Ok)?.value ?: return
        val stored = trashedName(r.id, r.originalName)
        var found = entries.firstOrNull { it.name == stored }
            ?: entries.firstOrNull { it.name == r.originalName && it.isDirectory == r.isDir && it.ref.key() !in claimed }
        if (dir == null || found == null) { trash.setState(r.id, STATE_ABANDONED); return } // it never left its folder
        if (found.name != stored) (b.rename(found.ref, stored) as? StorageResult.Ok)?.value?.let { found = it }
        val rec = r.copy(trashedKey = found!!.ref.key(), state = STATE_TRASHED)
        trash.upsert(rec)
        runCatching { writeSidecar(b, dir.ref, rec, found!!.name) }
    }

    /** Marks records whose item vanished; finishes records left mid-move by a crash. */
    suspend fun reconcile() = engine.exclusive {
        val all = trash.all()
        val claimed = all.mapNotNull { it.trashedKey.ifEmpty { null } }.toSet()
        for (r in all) {
            // An empty key means "moving" was the last thing written. Builds 1 to 3 marked these MISSING.
            if (r.trashedKey.isEmpty() && (r.state == STATE_MOVING || r.state == STATE_MISSING)) { rescue(r, claimed); continue }
            when (r.state) {
                STATE_TRASHED, STATE_RESTORING -> {
                    val ref = NodeRef.fromKey(r.trashedKey)
                    val p = ref?.let { granted(it) } ?: continue
                    when (val st = p.second.stat(ref)) {
                        is StorageResult.Failure -> if (st.code == ErrorCode.NOT_FOUND) trash.setState(r.id, STATE_MISSING)
                        is StorageResult.Ok -> if (r.state == STATE_RESTORING) {
                            // A crash after moving out must never make a restored file eligible for purge.
                            trash.setState(r.id, if (inTrash(p.first, p.second, st.value)) STATE_TRASHED else STATE_RESTORED)
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    /** Re-import sidecars found in a source's trash folder (e.g. after reinstall). Paths are re-validated in the grant. */
    suspend fun importSidecars(sourceId: String): Int = engine.exclusive {
        val s = sources.source(sourceId) ?: return@exclusive 0
        if (sources.accessOf(s) != AccessState.GRANTED) return@exclusive 0
        val b = sources.backendFor(s)
        val dir = (b.findChild(s.rootRef, TRASH_DIR) as? StorageResult.Ok)?.value ?: return@exclusive 0
        val entries = (b.list(dir.ref) as? StorageResult.Ok)?.value ?: return@exclusive 0
        var n = 0
        for (f in entries.filter { it.name.endsWith(SIDECAR_SUFFIX) && !it.isDirectory && (it.size ?: 0) < 64_000 }) {
            val text = runCatching {
                (b.openRead(f.ref) as? StorageResult.Ok)?.value?.use { input ->
                    val data = ByteArray(64_000)
                    var size = 0
                    while (size < data.size) {
                        val n = input.read(data, size, data.size - size)
                        if (n < 0) return@use String(data, 0, size, Charsets.UTF_8)
                        if (n == 0) break
                        size += n
                    }
                    null
                }
            }.getOrNull() ?: continue
            val m = MiniJson.read(text) ?: continue
            val id = m["id"] as? String ?: continue
            if (!validId(id) || f.name != id + SIDECAR_SUFFIX || trash.get(id) != null) continue
            val trashedName = m["trashedName"] as? String ?: continue
            if (!trashedName.startsWith(id.take(8) + "-")) continue
            val item = entries.firstOrNull { it.name == trashedName } ?: continue
            val parentKey = (m["originalParentKey"] as? String)?.takeIf { NodeRef.fromKey(it)?.sourceId == s.id } ?: ""
            trash.upsert(
                TrashRecordEntity(
                    id = id, sourceId = s.id, originalParentKey = parentKey, originalParentLabel = (m["originalParentLabel"] as? String) ?: "",
                    originalName = (m["originalName"] as? String)?.takeIf { FileNames.validate(it) == null } ?: trashedName,
                    trashedKey = item.ref.key(), mechanism = MECHANISM, trashedAt = (m["trashedAt"] as? Long) ?: clock(),
                    expiresAt = null, size = item.size, isDir = item.isDirectory, state = STATE_TRASHED,
                ),
            )
            n++
        }
        n
    }

    private suspend fun log(kind: OpKind, rows: List<Triple<String, String, ItemState>>) {
        val d = ops ?: return
        if (rows.isEmpty()) return
        val now = clock()
        val id = UUID.randomUUID().toString()
        val outcome = StateMachine.outcome(rows.map { it.third })
        d.insertOp(
            OperationEntity(
                id = id, kind = kind.name, state = if (outcome == BatchOutcome.EMPTY) BatchOutcome.DONE.name else outcome.name,
                destKey = null, destLabel = null, policy = "KEEP_BOTH", verifyFull = false, createdAt = now, updatedAt = now,
                totalItems = rows.size, doneItems = rows.count { it.third == ItemState.DONE }, totalBytes = null, doneBytes = 0, summary = null,
            ),
        )
        d.insertItems(rows.mapIndexed { i, (key, name, st) ->
            OperationItemEntity(
                id = UUID.randomUUID().toString(), opId = id, position = i, parentItemId = null, srcKey = key, srcName = name,
                srcSize = null, srcModified = null, srcIsDir = false, mode = "-", itemPolicy = null, tempName = null, tempKey = null,
                finalKey = null, finalName = null, srcHash = null, state = st.name, bytes = 0, errorCode = null, errorDetail = null, updatedAt = now,
            )
        })
    }

    companion object {
        const val TRASH_DIR = ".MoFileTrash"

        /** MoFile's own folders. They are never listed, indexed or offered as a place to put things. */
        fun isOwnFolder(name: String) = name == TRASH_DIR || name.startsWith(Vault.DIR)
        const val SIDECAR_SUFFIX = ".mofile-trash.json"
        const val MECHANISM = "MOFILE_TRASH"
        const val STATE_MOVING = "MOVING"
        const val STATE_TRASHED = "TRASHED"
        const val STATE_RESTORING = "RESTORING"
        const val STATE_RESTORED = "RESTORED"
        const val STATE_DELETED = "DELETED"
        const val STATE_MISSING = "MISSING"
        const val STATE_ABANDONED = "ABANDONED"

        fun trashedName(id: String, name: String): String {
            val prefix = id.take(8) + "-"
            val sb = StringBuilder(prefix)
            var bytes = prefix.length
            for (ch in name) {
                val n = ch.toString().toByteArray().size
                if (bytes + n > 250) break
                sb.append(ch); bytes += n
            }
            return sb.toString()
        }
    }
}
