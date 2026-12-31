package net.iegy.mofile.storage.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ConflictPolicy
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.core.ops.StateMachine
import net.iegy.mofile.core.util.Hashing
import net.iegy.mofile.core.util.safeAdd
import net.iegy.mofile.core.util.sumKnown
import net.iegy.mofile.storage.db.DestinationDao
import net.iegy.mofile.storage.db.DestinationHistoryEntity
import net.iegy.mofile.storage.db.OperationDao
import net.iegy.mofile.storage.db.OperationEntity
import net.iegy.mofile.storage.db.OperationItemEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class ItemProblem { NOT_FOUND, ACCESS_DENIED, UNAVAILABLE, INSIDE_SELF, UNKNOWN_RELATION, SAME_FOLDER }

enum class Blocker { DEST_UNAVAILABLE, DEST_READ_ONLY, DEST_NOT_FOLDER, NO_SPACE, NOTHING_TO_DO }

data class PlannedItem(
    val ref: NodeRef,
    val name: String,
    val isDirectory: Boolean,
    val mime: String?,
    /** Sum of known file sizes for folders; null when any size is unknown. */
    val size: Long?,
    val files: Int,
    /** Name of the existing item in the destination with the same (case-insensitive) name. */
    val conflictWith: String?,
    val problem: ItemProblem?,
)

data class PreflightReport(
    val kind: OpKind,
    val dest: NodeRef,
    val destLabel: String,
    val items: List<PlannedItem>,
    val fileCount: Int,
    val folderCount: Int,
    val totalBytes: Long?,
    val freeBytes: Long?,
    /** A same-volume atomic move needs no free space; copies do. */
    val needsSpace: Boolean,
    val blockers: List<Blocker>,
    /** Scan stopped at the safety limit: counts are lower bounds. */
    val truncated: Boolean,
) {
    val conflicts: List<PlannedItem> get() = items.filter { it.problem == null && it.conflictWith != null }
    val runnable: List<PlannedItem> get() = items.filter { it.problem == null }
}

data class LiveProgress(
    val opId: String,
    val currentName: String?,
    val bytesDone: Long,
    val totalBytes: Long?,
    val filesDone: Int,
    val totalFiles: Int,
    /** bytes per second, exponentially smoothed */
    val speed: Double,
)

data class MovedRef(val oldKey: String, val newKey: String, val newName: String)

data class RunResult(val opId: String, val outcome: BatchOutcome, val moved: List<MovedRef>)

/**
 * Copy/move engine (spec §5). Rules enforced here:
 *  - whatever [recover] needs is persisted before each external effect and confirmed after it. Steps in between
 *    ([step]) stay in memory: writing all ten of them took longer than copying a small file;
 *  - data is written to a uniquely named temp entry, verified, then committed by rename;
 *  - nothing is ever overwritten: conflicts become "keep both" or "skip";
 *  - a non-atomic move deletes the source only after a full SHA-256 re-read of the destination matches and the
 *    source fingerprint is unchanged; otherwise the item ends as COPIED_SOURCE_REMAINS;
 *  - only one copy/move runs at a time ([lane]) to avoid double execution. Small actions (trash, rename, new
 *    folder) have their own lane, so they never wait for a long copy. That is safe because a copy re-checks its
 *    source before finishing and never replaces a name: a change made meanwhile fails that item, nothing is lost.
 */
class OperationEngine(
    private val sources: SourceAccess,
    private val ops: OperationDao,
    private val destinations: DestinationDao?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scanLimit: Int = 50_000,
) {
    private val lane = Mutex()
    private val quickLane = Mutex()

    /** Runs a small file action, one at a time, without waiting for a running copy or move. */
    suspend fun <T> exclusive(block: suspend () -> T): T = quickLane.withLock { withContext(Dispatchers.IO) { block() } }
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val _progress = MutableStateFlow<Map<String, LiveProgress>>(emptyMap())
    val progress: StateFlow<Map<String, LiveProgress>> = _progress

    /** Hook used by tests to simulate a crash at a given step (returns true = "die here"). */
    @Volatile var crashPoint: ((step: String, item: OperationItemEntity) -> Boolean)? = null

    class SimulatedCrash : RuntimeException("simulated crash")

    // ---------------------------------------------------------------- preflight

    suspend fun preflight(kind: OpKind, refs: List<NodeRef>, dest: NodeRef): PreflightReport = withContext(Dispatchers.IO) {
        require(kind == OpKind.COPY || kind == OpKind.MOVE)
        val blockers = ArrayList<Blocker>()
        val destSource = sources.source(dest.sourceId)
        val destBackend = destSource?.let { sources.backendFor(it) }
        var destLabel = dest.id.substringAfterLast('/').substringAfterLast(':')
        var destNames: Set<String> = emptySet()
        if (destSource == null || destBackend == null || sources.accessOf(destSource) != AccessState.GRANTED) {
            blockers += Blocker.DEST_UNAVAILABLE
        } else {
            when (val st = destBackend.stat(dest)) {
                is StorageResult.Ok -> {
                    destLabel = st.value.name
                    if (!st.value.isDirectory) blockers += Blocker.DEST_NOT_FOLDER
                    else if (!st.value.caps.canCreateChild || !sources.writable(destSource)) blockers += Blocker.DEST_READ_ONLY
                }
                else -> blockers += Blocker.DEST_UNAVAILABLE
            }
            destBackend.list(dest).let { if (it is StorageResult.Ok) destNames = it.value.map { e -> e.name.lowercase() }.toSet() }
        }
        val destPath = destSource?.let { Identity.physicalPath(it, dest) }
        val destAnc = destBackend?.ancestors(dest)?.map { it.key() }

        val items = ArrayList<PlannedItem>()
        var files = 0
        var folders = 0
        val sizes = ArrayList<Long?>()
        var truncated = false
        var allSameVolumeMove = kind == OpKind.MOVE
        val selected = HashSet<String>()
        for (ref in refs.distinctBy { it.key() }) {
            val s = sources.source(ref.sourceId)
            if (s == null) {
                items += PlannedItem(ref, ref.id, false, null, null, 0, null, ItemProblem.UNAVAILABLE); continue
            }
            if (sources.accessOf(s) != AccessState.GRANTED) {
                items += PlannedItem(ref, ref.id, false, null, null, 0, null, ItemProblem.ACCESS_DENIED); continue
            }
            val b = sources.backendFor(s)
            val e = when (val st = b.stat(ref)) {
                is StorageResult.Ok -> st.value
                is StorageResult.Failure -> {
                    val p = when (st.code) {
                        ErrorCode.ACCESS_DENIED -> ItemProblem.ACCESS_DENIED
                        ErrorCode.NOT_FOUND -> ItemProblem.NOT_FOUND
                        else -> ItemProblem.UNAVAILABLE
                    }
                    items += PlannedItem(ref, ref.id, false, null, null, 0, null, p); continue
                }
                is StorageResult.Unsupported -> {
                    items += PlannedItem(ref, ref.id, false, null, null, 0, null, ItemProblem.UNAVAILABLE); continue
                }
            }
            val identity = Identity.physicalPath(s, ref)?.let { "path:$it" } ?: Identity.identityKey(s, ref)
            if (!selected.add(identity)) continue
            if (ref.sourceId != dest.sourceId) allSameVolumeMove = false
            // Relation between source and destination (T04).
            var problem: ItemProblem? = null
            val srcPath = Identity.physicalPath(s, ref)
            val srcParentKey = b.ancestors(ref)?.getOrNull(1)?.key()
            if (e.isDirectory) {
                val inside: Boolean? = when {
                    srcPath != null && destPath != null -> Identity.isWithin(destPath.lowercase(), srcPath.lowercase())
                    ref.sourceId == dest.sourceId && destAnc != null -> ref.key() in destAnc
                    destSource != null && Identity.authorityOf(s) != Identity.authorityOf(destSource) -> false
                    else -> null
                }
                problem = when (inside) {
                    true -> ItemProblem.INSIDE_SELF
                    null -> ItemProblem.UNKNOWN_RELATION
                    false -> null
                }
            }
            val sameFolder = srcParentKey == dest.key() || (srcPath != null && destPath != null && srcPath.substringBeforeLast('/').equals(destPath, ignoreCase = true))
            if (problem == null && kind == OpKind.MOVE && sameFolder) problem = ItemProblem.SAME_FOLDER

            var itemFiles = 0
            var itemSize: Long? = e.size
            if (e.isDirectory) {
                folders++
                val scan = scanTree(b, ref, scanLimit - files)
                itemFiles = scan.files
                folders += scan.folders
                itemSize = scan.bytes
                if (scan.truncated) truncated = true
            } else {
                itemFiles = 1
            }
            files += itemFiles
            if (problem == null) sizes += itemSize
            val conflict = if (e.name.lowercase() in destNames) e.name else null
            items += PlannedItem(ref, e.name, e.isDirectory, e.mime, itemSize, itemFiles, conflict, problem)
        }
        val total = sumKnown(sizes)
        val free = destBackend?.freeSpace(dest)
        val needsSpace = !allSameVolumeMove
        if (needsSpace && total != null && free != null && free < total) blockers += Blocker.NO_SPACE
        if (items.none { it.problem == null }) blockers += Blocker.NOTHING_TO_DO
        PreflightReport(kind, dest, destLabel, items, files, folders, total, free, needsSpace, blockers, truncated)
    }

    private data class Scan(val files: Int, val folders: Int, val bytes: Long?, val truncated: Boolean)

    private fun scanTree(b: StorageBackend, root: NodeRef, limit: Int): Scan {
        var files = 0
        var folders = 0
        var bytes: Long? = 0L
        val stack = ArrayDeque<NodeRef>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty()) {
            if (visited >= limit) return Scan(files, folders, null, true)
            val dir = stack.removeLast()
            val list = b.list(dir)
            if (list !is StorageResult.Ok) { bytes = null; continue }
            for (c in list.value) {
                visited++
                if (c.isDirectory) { folders++; stack.addLast(c.ref) } else {
                    files++
                    bytes = if (bytes == null || c.size == null) null else safeAdd(bytes, c.size!!)
                }
            }
        }
        return Scan(files, folders, bytes, false)
    }

    // ---------------------------------------------------------------- enqueue

    /**
     * Persist the operation. [decisions] holds the user's per-item choice for conflicts (the "ask me" flow);
     * items without a decision use [defaultPolicy]. REPLACE is never executed: it is treated as KEEP_BOTH.
     */
    suspend fun enqueue(
        report: PreflightReport,
        defaultPolicy: ConflictPolicy,
        decisions: Map<String, ConflictPolicy> = emptyMap(),
        verifyFull: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val now = clock()
        val opId = UUID.randomUUID().toString()
        val rows = report.items.mapIndexed { i, p ->
            val problemState = if (p.problem != null) ItemState.FAILED else ItemState.QUEUED
            OperationItemEntity(
                id = UUID.randomUUID().toString(), opId = opId, position = i, parentItemId = null,
                srcKey = p.ref.key(), srcName = p.name, srcSize = p.size, srcModified = null, srcIsDir = p.isDirectory,
                mode = if (report.kind == OpKind.MOVE && p.ref.sourceId == report.dest.sourceId) MODE_ATOMIC else MODE_STREAM,
                itemPolicy = (decisions[p.ref.key()] ?: defaultPolicy).let { if (it == ConflictPolicy.REPLACE || it == ConflictPolicy.ASK) ConflictPolicy.KEEP_BOTH else it }.name,
                tempName = null, tempKey = null, finalKey = null, finalName = null, srcHash = null,
                state = problemState.name, bytes = 0, errorCode = p.problem?.name, errorDetail = null, updatedAt = now,
            )
        }
        ops.insertOp(
            OperationEntity(
                id = opId, kind = report.kind.name, state = BatchOutcome.RUNNING.name, destKey = report.dest.key(),
                destLabel = report.destLabel, policy = defaultPolicy.name, verifyFull = verifyFull, createdAt = now, updatedAt = now,
                totalItems = report.runnable.sumOf { it.files }, doneItems = 0, totalBytes = report.totalBytes, doneBytes = 0, summary = null,
            ),
        )
        ops.insertItems(rows)
        opId
    }

    fun cancel(opId: String) { cancelled += opId }

    // ---------------------------------------------------------------- run

    private inner class Ctx(val op: OperationEntity) {
        val isMove = op.kind == OpKind.MOVE.name
        var bytesDone = 0L
        var filesDone = 0
        var lastEmit = 0L
        var lastBytes = 0L
        var speed = 0.0
        var current: String? = null
        val destNames = HashMap<String, MutableSet<String>>()
        fun isCancelled() = op.id in cancelled

        private val places = HashMap<String, Pair<Long, Pair<Source, StorageBackend>>>()

        /** The place behind [key] while access to it holds. Asked again every second, not several times per file. */
        suspend fun place(key: String): Pair<Source, StorageBackend>? {
            val id = NodeRef.fromKey(key)?.sourceId ?: return null
            val now = System.nanoTime()
            places[id]?.let { (at, p) -> if (now - at < 1_000_000_000L) return p }
            return sourceAndBackend(key)?.also { places[id] = now to it }
        }
    }

    suspend fun run(opId: String): RunResult = lane.withLock {
        withContext(Dispatchers.IO) {
            val op = ops.get(opId) ?: return@withContext RunResult(opId, BatchOutcome.EMPTY, emptyList())
            var opRow = op.copy(state = BatchOutcome.RUNNING.name, updatedAt = clock())
            ops.updateOp(opRow)
            val ctx = Ctx(opRow)
            val existing = ops.items(opId)
            ctx.filesDone = existing.count { !it.srcIsDir && (it.state == ItemState.DONE.name || it.state == ItemState.SKIPPED.name || it.state == ItemState.COPIED_SOURCE_REMAINS.name) }
            ctx.bytesDone = existing.filter { !it.srcIsDir && it.state == ItemState.DONE.name }.fold(0L) { a, i -> safeAdd(a, i.bytes) }
            val destRef = NodeRef.fromKey(op.destKey ?: "")
            val top = existing.filter { it.parentItemId == null }.sortedBy { it.position }
            for (item in top) {
                if (destRef == null) break
                runItem(ctx, ops.item(item.id) ?: continue, destRef)
            }
            emit(ctx, force = true)
            val all = ops.items(opId)
            val outcome = StateMachine.outcome(all.map { ItemState.valueOf(it.state) })
            val moved = if (ctx.isMove) all.filter { it.parentItemId == null && it.state == ItemState.DONE.name && it.finalKey != null }
                .map { MovedRef(it.srcKey, it.finalKey!!, it.finalName ?: it.srcName) } else emptyList()
            opRow = (ops.get(opId) ?: opRow).copy(
                state = outcome.name, updatedAt = clock(), doneItems = ctx.filesDone, doneBytes = ctx.bytesDone,
            )
            ops.updateOp(opRow)
            recordDestinations(opRow, all)
            _progress.update { it - opId }
            cancelled.remove(opId)
            RunResult(opId, outcome, moved)
        }
    }

    private suspend fun recordDestinations(op: OperationEntity, items: List<OperationItemEntity>) {
        val d = destinations ?: return
        val destKey = op.destKey ?: return
        val done = items.filter { it.parentItemId == null && it.state == ItemState.DONE.name }
        if (done.isEmpty()) return
        val cats = done.map { FileNames.category(it.srcName, FileNames.guessMime(it.srcName), it.srcIsDir).name }.toSet()
        for (c in cats) {
            val prev = d.get(destKey, c)
            d.upsert(
                DestinationHistoryEntity(
                    id = prev?.id ?: 0, destKey = destKey, label = op.destLabel ?: "", category = c,
                    count = (prev?.count ?: 0) + 1, lastUsed = clock(),
                ),
            )
        }
    }

    private suspend fun save(i: OperationItemEntity): OperationItemEntity {
        val n = i.copy(updatedAt = clock())
        ops.updateItem(n)
        return n
    }

    private suspend fun to(i: OperationItemEntity, s: ItemState, code: String? = i.errorCode, detail: String? = i.errorDetail): OperationItemEntity {
        val from = ItemState.valueOf(i.state)
        if (from != s) StateMachine.require(from, s)
        return save(i.copy(state = s.name, errorCode = code, errorDetail = detail))
    }

    /** A checked transition kept in memory, saved together with the next [save] or [to]. */
    private fun step(i: OperationItemEntity, s: ItemState): OperationItemEntity {
        StateMachine.require(ItemState.valueOf(i.state), s)
        return i.copy(state = s.name)
    }

    private fun crash(step: String, i: OperationItemEntity) {
        if (crashPoint?.invoke(step, i) == true) throw SimulatedCrash()
    }

    private suspend fun fail(i: OperationItemEntity, code: ErrorCode, detail: String? = null): OperationItemEntity {
        var cur = i
        // Walk to FAILED through a legal path.
        if (ItemState.valueOf(cur.state) == ItemState.QUEUED) cur = to(cur, ItemState.PREFLIGHT)
        return to(cur, ItemState.FAILED, code.name, detail)
    }

    private suspend fun runItem(ctx: Ctx, item0: OperationItemEntity, destParent: NodeRef) {
        var item = item0
        val st = ItemState.valueOf(item.state)
        // Terminal items are never repeated; INTERRUPTED / WAITING items need a user decision first.
        if (st != ItemState.QUEUED) return
        if (ctx.isCancelled()) { to(item, ItemState.CANCELLED); return }
        try {
            item = if (item.srcIsDir) runFolder(ctx, item, destParent) else runFile(ctx, item, destParent)
        } catch (e: SimulatedCrash) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val cur = ops.item(item.id) ?: item
            if (!ItemState.valueOf(cur.state).terminal) {
                cleanupTemp(cur)
                forceFail(cur, ErrorCode.UNKNOWN, e.javaClass.simpleName)
            }
        }
    }

    /** Marks FAILED from any non-terminal state (used only for unexpected exceptions). */
    private suspend fun forceFail(i: OperationItemEntity, code: ErrorCode, detail: String?) {
        save(i.copy(state = ItemState.FAILED.name, errorCode = code.name, errorDetail = detail))
    }

    private suspend fun sourceAndBackend(key: String): Pair<Source, StorageBackend>? {
        val ref = NodeRef.fromKey(key) ?: return null
        val s = sources.source(ref.sourceId) ?: return null
        if (sources.accessOf(s) != AccessState.GRANTED) return null
        return s to sources.backendFor(s)
    }

    private fun namesIn(ctx: Ctx, b: StorageBackend, dir: NodeRef): MutableSet<String> =
        ctx.destNames.getOrPut(dir.key()) {
            when (val l = b.list(dir)) {
                is StorageResult.Ok -> l.value.map { it.name.lowercase() }.toMutableSet()
                else -> mutableSetOf()
            }
        }

    private sealed interface NameDecision {
        data class Use(val name: String) : NameDecision
        data object Skip : NameDecision
        data object Fail : NameDecision
    }

    private fun decideName(ctx: Ctx, b: StorageBackend, dir: NodeRef, wanted: String, policy: ConflictPolicy): NameDecision {
        val names = namesIn(ctx, b, dir)
        if (wanted.lowercase() !in names) return NameDecision.Use(wanted)
        if (policy == ConflictPolicy.SKIP) return NameDecision.Skip
        val alt = FileNames.keepBothName(wanted) { it.lowercase() in names } ?: return NameDecision.Fail
        return NameDecision.Use(alt)
    }

    // ------------------------------------------------------------ files

    private suspend fun runFile(ctx: Ctx, item0: OperationItemEntity, destParent: NodeRef): OperationItemEntity {
        var item = step(item0, ItemState.PREFLIGHT)
        ctx.current = item.srcName
        val src = ctx.place(item.srcKey) ?: return fail(item, ErrorCode.ACCESS_DENIED)
        val dst = ctx.place(destParent.key()) ?: return fail(item, ErrorCode.UNAVAILABLE, "destination")
        val (_, sb) = src
        val (_, db) = dst
        val srcRef = NodeRef.fromKey(item.srcKey)!!
        val before = when (val s = sb.stat(srcRef)) {
            is StorageResult.Ok -> s.value
            is StorageResult.Failure -> return fail(item, s.code)
            is StorageResult.Unsupported -> return fail(item, ErrorCode.UNAVAILABLE)
        }
        item = item.copy(srcSize = before.size, srcModified = before.modified)
        val policy = ConflictPolicy.valueOf(item.itemPolicy ?: ConflictPolicy.KEEP_BOTH.name)

        // Same-volume atomic move: provider rename/move semantics are known, no copy needed.
        if (item.mode == MODE_ATOMIC) {
            val names = namesIn(ctx, db, destParent)
            if (before.name.lowercase() !in names) {
                item = to(item, ItemState.RUNNING)
                crash("atomic-before", item)
                when (val m = sb.move(srcRef, destParent)) {
                    is StorageResult.Ok -> {
                        names += m.value.name.lowercase()
                        item = to(item, ItemState.VERIFYING)
                        item = to(item.copy(finalKey = m.value.ref.key(), finalName = m.value.name, bytes = before.size ?: 0), ItemState.COMMITTING)
                        item = to(item, ItemState.DONE)
                        countFile(ctx, item, before.size ?: 0)
                        return item
                    }
                    is StorageResult.Failure -> if (m.code != ErrorCode.ALREADY_EXISTS) return to(item, ItemState.FAILED, m.code.name, "move")
                    is StorageResult.Unsupported -> Unit
                }
                // Fall back to copy + verify + delete; restart the item from PREFLIGHT.
                item = save(item.copy(state = ItemState.PREFLIGHT.name, mode = MODE_STREAM))
            } else {
                item = save(item.copy(mode = MODE_STREAM))
            }
        }

        val decision = decideName(ctx, db, destParent, before.name, policy)
        val finalWanted = when (decision) {
            is NameDecision.Use -> decision.name
            NameDecision.Skip -> { val r = to(item, ItemState.SKIPPED); countFile(ctx, r, 0); return r }
            NameDecision.Fail -> return fail(item, ErrorCode.ALREADY_EXISTS)
        }
        val free = db.freeSpace(destParent)
        if (free != null && before.size != null && free < before.size!!) return fail(item, ErrorCode.NO_SPACE)

        val tmpName = tempName(item.id, finalWanted)
        item = to(item.copy(tempName = tmpName, finalName = finalWanted), ItemState.RUNNING)
        crash("before-temp", item)
        val temp = when (val c = db.createExclusive(destParent, tmpName, "application/octet-stream", directory = false, assumeAbsent = true)) {
            is StorageResult.Ok -> c.value
            is StorageResult.Failure -> return to(item, ItemState.FAILED, c.code.name, "create")
            is StorageResult.Unsupported -> return to(item, ItemState.FAILED, ErrorCode.UNAVAILABLE.name, "create")
        }
        item = save(item.copy(tempKey = temp.ref.key(), tempName = temp.name))
        namesIn(ctx, db, destParent) += temp.name.lowercase()

        // Stream copy with a fixed 64 KiB buffer, hashing what was read.
        val copied = copyInto(ctx, sb, srcRef, db, temp.ref)
        when (copied) {
            is CopyOutcome.Cancelled -> { deleteOwned(db, temp.ref); return to(item.copy(tempKey = null), ItemState.CANCELLED) }
            is CopyOutcome.Error -> { deleteOwned(db, temp.ref); return to(item.copy(tempKey = null), ItemState.FAILED, copied.code.name, copied.detail) }
            is CopyOutcome.Done -> Unit
        }
        val done = copied as CopyOutcome.Done
        item = item.copy(srcHash = done.sha256, bytes = done.bytes)
        crash("after-write", item)
        item = step(item, ItemState.VERIFYING)

        // The source must be the same file we started with (T07).
        val after = (sb.stat(srcRef) as? StorageResult.Ok)?.value
        val sourceSame = after != null && after.size == before.size && after.modified == before.modified &&
            (before.size == null || before.size == done.bytes)
        if (!sourceSame) {
            deleteOwned(db, temp.ref)
            return to(item.copy(tempKey = null), ItemState.FAILED, ErrorCode.SOURCE_CHANGED.name, null)
        }
        // Size check is always done; full re-read when requested and always before a source delete.
        val tempStat = (db.stat(temp.ref) as? StorageResult.Ok)?.value
        if (tempStat == null || (tempStat.size != null && tempStat.size != done.bytes)) {
            deleteOwned(db, temp.ref)
            return to(item.copy(tempKey = null), ItemState.FAILED, ErrorCode.VERIFY_FAILED.name, "size")
        }
        if (ctx.isMove || ctx.op.verifyFull) {
            val reread = hashOf(db, temp.ref)
            if (reread == null || reread != done.sha256) {
                deleteOwned(db, temp.ref)
                return to(item.copy(tempKey = null), ItemState.FAILED, ErrorCode.VERIFY_FAILED.name, if (reread == null) "reread" else "hash")
            }
        }
        item = to(item, ItemState.COMMITTING)
        crash("before-commit", item)
        // rename() refuses an existing name, so the folder is listed again only when something else really took the
        // name meanwhile. Listing it for every file made copying thousands of files take the square of the time.
        var commitName = finalWanted
        var renamed = db.rename(temp.ref, commitName)
        var tries = 0
        while (renamed is StorageResult.Failure && renamed.code == ErrorCode.ALREADY_EXISTS && tries++ < 5) {
            ctx.destNames.remove(destParent.key())
            val next = decideName(ctx, db, destParent, finalWanted, ConflictPolicy.KEEP_BOTH) as? NameDecision.Use ?: break
            commitName = next.name
            item = save(item.copy(finalName = commitName)) // so that recovery looks for the right name
            renamed = db.rename(temp.ref, commitName)
        }
        val committed: Entry = when (val r = renamed) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> {
                deleteOwned(db, temp.ref)
                return to(item.copy(tempKey = null), ItemState.FAILED, r.code.name, "commit")
            }
            is StorageResult.Unsupported -> {
                // Provider cannot rename: leave no temp behind, write straight into an exclusive final document.
                deleteOwned(db, temp.ref)
                val direct = directWrite(ctx, sb, srcRef, db, destParent, commitName, done.sha256)
                    ?: return to(item.copy(tempKey = null), ItemState.FAILED, ErrorCode.VERIFY_FAILED.name, "direct")
                direct
            }
        }
        namesIn(ctx, db, destParent).apply { remove(temp.name.lowercase()); add(committed.name.lowercase()) }
        // Not saved yet: until the next save, recovery finds the file by its final name and checks its content.
        item = item.copy(finalKey = committed.ref.key(), finalName = committed.name)
        before.modified?.let { db.setModified(committed.ref, it) } // best effort: a photo keeps its date
        crash("after-commit", item)
        item = item.copy(tempKey = null)

        if (!ctx.isMove) {
            item = to(item, ItemState.DONE)
            countFile(ctx, item, done.bytes)
            return item
        }
        item = to(item, ItemState.SOURCE_DELETE_PENDING)
        crash("before-source-delete", item)
        val still = (sb.stat(srcRef) as? StorageResult.Ok)?.value
        // Providers can lose the renamed entry or return coarse/unknown modification times.
        // Keep both if either end changed, cannot be read, or cancellation arrived after commit.
        if (ctx.isCancelled() || hashOf(db, committed.ref, ctx::isCancelled) != done.sha256) {
            val code = if (ctx.isCancelled()) ErrorCode.CANCELLED else ErrorCode.VERIFY_FAILED
            return to(item, ItemState.COPIED_SOURCE_REMAINS, code.name, "final destination")
        }
        if (still == null || still.isDirectory || still.size != before.size || still.modified != before.modified ||
            hashOf(sb, srcRef, ctx::isCancelled) != done.sha256 || ctx.isCancelled()
        ) {
            item = to(item, ItemState.COPIED_SOURCE_REMAINS, ErrorCode.SOURCE_CHANGED.name, null)
            countFile(ctx, item, done.bytes)
            return item
        }
        // The re-read above can come from memory: make sure the bytes are on the card before the original goes.
        val flushed = db.sync(committed.ref)
        if (flushed is StorageResult.Failure) {
            item = to(item, ItemState.COPIED_SOURCE_REMAINS, flushed.code.name, "sync")
            countFile(ctx, item, done.bytes)
            return item
        }
        item = when (val del = sb.delete(srcRef)) {
            is StorageResult.Ok -> to(item, ItemState.DONE)
            is StorageResult.Failure -> to(item, ItemState.COPIED_SOURCE_REMAINS, del.code.name, "source delete")
            is StorageResult.Unsupported -> to(item, ItemState.COPIED_SOURCE_REMAINS, ErrorCode.ACCESS_DENIED.name, "source delete")
        }
        countFile(ctx, item, done.bytes)
        return item
    }

    private fun countFile(ctx: Ctx, item: OperationItemEntity, bytes: Long) {
        ctx.filesDone++
        if (item.state == ItemState.DONE.name || item.state == ItemState.COPIED_SOURCE_REMAINS.name) {
            // bytes were already counted while streaming for STREAM mode
            if (item.mode == MODE_ATOMIC) ctx.bytesDone = safeAdd(ctx.bytesDone, bytes)
        }
        emit(ctx, force = false)
    }

    private sealed interface CopyOutcome {
        data class Done(val bytes: Long, val sha256: String) : CopyOutcome
        data object Cancelled : CopyOutcome
        data class Error(val code: ErrorCode, val detail: String?) : CopyOutcome
    }

    private fun copyInto(ctx: Ctx, sb: StorageBackend, src: NodeRef, db: StorageBackend, target: NodeRef): CopyOutcome {
        val input = when (val r = sb.openRead(src)) {
            is StorageResult.Ok -> r.value
            is StorageResult.Failure -> return CopyOutcome.Error(r.code, "open source")
            is StorageResult.Unsupported -> return CopyOutcome.Error(ErrorCode.UNAVAILABLE, "open source")
        }
        val output = when (val w = db.openWrite(target)) {
            is StorageResult.Ok -> w.value
            is StorageResult.Failure -> { input.close(); return CopyOutcome.Error(w.code, "open target") }
            is StorageResult.Unsupported -> { input.close(); return CopyOutcome.Error(ErrorCode.UNAVAILABLE, "open target") }
        }
        val startBytes = ctx.bytesDone
        return try {
            val res = input.use { i ->
                output.use { o ->
                    Hashing.copyHashing(i, o, isCancelled = { ctx.isCancelled() }) { n ->
                        ctx.bytesDone = safeAdd(startBytes, n)
                        emit(ctx, force = false)
                    }
                }
            }
            if (res == null) { ctx.bytesDone = startBytes; CopyOutcome.Cancelled } else CopyOutcome.Done(res.first, res.second)
        } catch (e: java.io.IOException) {
            ctx.bytesDone = startBytes
            val m = (e.message ?: "").lowercase()
            CopyOutcome.Error(if ("enospc" in m || "no space" in m) ErrorCode.NO_SPACE else ErrorCode.IO, e.javaClass.simpleName)
        } catch (e: SecurityException) {
            ctx.bytesDone = startBytes
            CopyOutcome.Error(ErrorCode.ACCESS_DENIED, null)
        }
    }

    private fun directWrite(ctx: Ctx, sb: StorageBackend, src: NodeRef, db: StorageBackend, dir: NodeRef, name: String, expected: String): Entry? {
        val e = (db.createExclusive(dir, name, null, directory = false) as? StorageResult.Ok)?.value ?: return null
        val r = copyInto(ctx, sb, src, db, e.ref)
        if (r !is CopyOutcome.Done || r.sha256 != expected || hashOf(db, e.ref) != expected) {
            deleteOwned(db, e.ref)
            return null
        }
        return e
    }

    private fun hashOf(b: StorageBackend, ref: NodeRef, cancelled: () -> Boolean = { false }): String? = when (val r = b.openRead(ref)) {
        is StorageResult.Ok -> try { r.value.use { Hashing.sha256(it, cancelled) } } catch (e: Exception) { null }
        else -> null
    }

    /** Deletes an entry this engine created (temp or partial). Never called on user files. */
    private fun deleteOwned(b: StorageBackend, ref: NodeRef) {
        try { b.delete(ref) } catch (_: Exception) {}
    }

    private suspend fun cleanupTemp(i: OperationItemEntity) {
        val key = i.tempKey ?: return
        val ref = NodeRef.fromKey(key) ?: return
        val s = sources.source(ref.sourceId) ?: return
        val b = sources.backendFor(s)
        val e = (b.stat(ref) as? StorageResult.Ok)?.value ?: return
        // Evidence of ownership: the recorded temp name with this item's id is still there.
        if (e.name == i.tempName && e.name.startsWith(TEMP_PREFIX + i.id.take(8))) deleteOwned(b, ref)
    }

    // ------------------------------------------------------------ folders

    private suspend fun runFolder(ctx: Ctx, item0: OperationItemEntity, destParent: NodeRef): OperationItemEntity {
        var item = to(item0, ItemState.PREFLIGHT)
        ctx.current = item.srcName
        val src = ctx.place(item.srcKey) ?: return fail(item, ErrorCode.ACCESS_DENIED)
        val dst = ctx.place(destParent.key()) ?: return fail(item, ErrorCode.UNAVAILABLE, "destination")
        val sb = src.second
        val db = dst.second
        val srcRef = NodeRef.fromKey(item.srcKey)!!
        val policy = ConflictPolicy.valueOf(item.itemPolicy ?: ConflictPolicy.KEEP_BOTH.name)

        if (item.mode == MODE_ATOMIC) {
            val names = namesIn(ctx, db, destParent)
            if (item.srcName.lowercase() !in names) {
                item = to(item, ItemState.RUNNING)
                when (val m = sb.move(srcRef, destParent)) {
                    is StorageResult.Ok -> {
                        names += m.value.name.lowercase()
                        item = to(item, ItemState.VERIFYING)
                        item = to(item.copy(finalKey = m.value.ref.key(), finalName = m.value.name), ItemState.COMMITTING)
                        item = to(item, ItemState.DONE)
                        // Count contained files as done for the progress figures.
                        val scan = scanTree(db, m.value.ref, scanLimit)
                        ctx.filesDone += scan.files
                        scan.bytes?.let { ctx.bytesDone = safeAdd(ctx.bytesDone, it) }
                        emit(ctx, force = true)
                        return item
                    }
                    is StorageResult.Failure -> if (m.code != ErrorCode.ALREADY_EXISTS) return to(item, ItemState.FAILED, m.code.name, "move")
                    is StorageResult.Unsupported -> Unit
                }
                item = save(item.copy(state = ItemState.PREFLIGHT.name, mode = MODE_STREAM))
            } else {
                item = save(item.copy(mode = MODE_STREAM))
            }
        }

        // Create (or reuse our own previously created) destination folder. Folders are never merged into an
        // existing user folder: a name conflict means "keep both" (new numbered folder) or "skip".
        var folderRef: NodeRef? = item.finalKey?.let { NodeRef.fromKey(it) }?.takeIf { (db.stat(it) as? StorageResult.Ok)?.value?.isDirectory == true }
        if (folderRef == null) {
            val name = when (val d = decideName(ctx, db, destParent, item.srcName, policy)) {
                is NameDecision.Use -> d.name
                NameDecision.Skip -> return to(item, ItemState.SKIPPED)
                NameDecision.Fail -> return fail(item, ErrorCode.ALREADY_EXISTS)
            }
            item = save(item.copy(finalName = name))
            item = to(item, ItemState.RUNNING)
            val created = when (val c = db.createExclusive(destParent, name, null, directory = true)) {
                is StorageResult.Ok -> c.value
                is StorageResult.Failure -> return to(item, ItemState.FAILED, c.code.name, "mkdir")
                is StorageResult.Unsupported -> return to(item, ItemState.FAILED, ErrorCode.UNAVAILABLE.name, "mkdir")
            }
            namesIn(ctx, db, destParent) += created.name.lowercase()
            ctx.destNames[created.ref.key()] = mutableSetOf()
            item = save(item.copy(finalKey = created.ref.key(), finalName = created.name))
            folderRef = created.ref
        } else {
            item = to(item, ItemState.RUNNING)
        }

        // Expand children once (idempotent on resume).
        var children = ops.children(item.id)
        if (children.isEmpty()) {
            val list = when (val l = sb.list(srcRef)) {
                is StorageResult.Ok -> l.value
                is StorageResult.Failure -> return to(item, ItemState.FAILED, l.code.name, "list")
                is StorageResult.Unsupported -> return to(item, ItemState.FAILED, ErrorCode.UNAVAILABLE.name, "list")
            }
            val now = clock()
            children = list.mapIndexed { idx, c ->
                OperationItemEntity(
                    id = UUID.randomUUID().toString(), opId = item.opId, position = idx, parentItemId = item.id,
                    srcKey = c.ref.key(), srcName = c.name, srcSize = c.size, srcModified = c.modified, srcIsDir = c.isDirectory,
                    mode = MODE_STREAM, itemPolicy = ConflictPolicy.KEEP_BOTH.name, tempName = null, tempKey = null,
                    finalKey = null, finalName = null, srcHash = null, state = ItemState.QUEUED.name, bytes = 0,
                    errorCode = null, errorDetail = null, updatedAt = now,
                )
            }
            if (children.isNotEmpty()) ops.insertItems(children)
        }
        for (c in children.sortedBy { it.position }) {
            if (ctx.isCancelled()) break
            runItem(ctx, ops.item(c.id) ?: continue, folderRef)
        }
        val kids = ops.children(item.id).map { ItemState.valueOf(it.state) }
        if (ctx.isCancelled() && kids.any { !it.terminal }) {
            ops.children(item.id).filter { it.state == ItemState.QUEUED.name }
                .forEach { to(it, ItemState.CANCELLED) }
            return to(item, ItemState.CANCELLED)
        }
        val allOk = kids.all { it == ItemState.DONE || it == ItemState.SKIPPED }
        if (!allOk) {
            val anyFailed = kids.any { it == ItemState.FAILED || it == ItemState.CANCELLED || it == ItemState.INTERRUPTED }
            if (anyFailed) return to(item, ItemState.FAILED, "CHILDREN", null)
        }
        item = to(item, ItemState.VERIFYING)
        item = to(item, ItemState.COMMITTING)
        // Last, because every file created inside changes the folder's own date.
        (sb.stat(srcRef) as? StorageResult.Ok)?.value?.modified?.let { db.setModified(folderRef, it) }
        if (!ctx.isMove) return to(item, ItemState.DONE)
        item = to(item, ItemState.SOURCE_DELETE_PENDING)
        // Remove the source folder only when it is verifiably empty and still the same folder.
        val remaining = (sb.list(srcRef) as? StorageResult.Ok)?.value
        if (remaining == null || remaining.isNotEmpty()) return to(item, ItemState.COPIED_SOURCE_REMAINS, null, "not empty")
        return when (sb.deleteEmptyDirectory(srcRef)) {
            is StorageResult.Ok -> to(item, ItemState.DONE)
            else -> to(item, ItemState.COPIED_SOURCE_REMAINS, ErrorCode.ACCESS_DENIED.name, "source delete")
        }
    }

    // ------------------------------------------------------------ progress

    private fun emit(ctx: Ctx, force: Boolean) {
        val now = clock()
        if (!force && now - ctx.lastEmit < 250) return
        val dt = (now - ctx.lastEmit).coerceAtLeast(1)
        val inst = (ctx.bytesDone - ctx.lastBytes).coerceAtLeast(0) * 1000.0 / dt
        ctx.speed = if (ctx.speed == 0.0) inst else ctx.speed * 0.8 + inst * 0.2
        ctx.lastEmit = now
        ctx.lastBytes = ctx.bytesDone
        val p = LiveProgress(ctx.op.id, ctx.current, ctx.bytesDone, ctx.op.totalBytes, ctx.filesDone, ctx.op.totalItems, ctx.speed)
        _progress.update { it + (ctx.op.id to p) }
    }

    // ------------------------------------------------------------ retry / recovery

    /** Re-queue only FAILED/CANCELLED items; DONE items are never repeated (T09). */
    suspend fun prepareRetry(opId: String): Int = exclusive {
        val op = ops.get(opId) ?: return@exclusive 0
        if (op.destKey == null || op.state == BatchOutcome.RUNNING.name) return@exclusive 0
        val items = ops.items(opId)
        var n = if (op.state == BatchOutcome.INTERRUPTED.name) items.count { it.state == ItemState.QUEUED.name } else 0
        for (i in items) {
            val s = ItemState.valueOf(i.state)
            if ((s == ItemState.FAILED || s == ItemState.CANCELLED) && i.errorCode !in PERMANENT_PROBLEMS) {
                // Children of a failed folder are retried through their parent; reset the parent too.
                save(i.copy(state = ItemState.QUEUED.name, errorCode = null, errorDetail = null, tempKey = null))
                n++
            }
        }
        if (n > 0) ops.updateOp(op.copy(state = BatchOutcome.RUNNING.name, updatedAt = clock()))
        n
    }

    /**
     * After process death: reconcile every unfinished item with what is really on storage (T08).
     * Never repeats a pending source delete; leaves the op INTERRUPTED until the user resumes it.
     */
    suspend fun recover(): List<String> = lane.withLock { withContext(Dispatchers.IO) { recoverAll() } } // never beside a running copy

    private suspend fun recoverAll(): List<String> {
        val touched = ArrayList<String>()
        for (op in ops.runnable()) {
            val isMove = op.kind == OpKind.MOVE.name
            for (i in ops.items(op.id)) {
                val s = ItemState.valueOf(i.state)
                if (s.terminal || s == ItemState.QUEUED || s == ItemState.WAITING_FOR_USER || s == ItemState.INTERRUPTED) continue
                var destVerified = false
                var sourcePresent = true
                val srcRef = NodeRef.fromKey(i.srcKey)
                val srcPair = sourceAndBackend(i.srcKey)
                if (srcPair != null && srcRef != null) sourcePresent = srcPair.second.stat(srcRef) is StorageResult.Ok
                if (!i.srcIsDir && (s == ItemState.COMMITTING || s == ItemState.SOURCE_DELETE_PENDING)) {
                    destVerified = verifyFinal(i)
                } else if (i.srcIsDir && s == ItemState.SOURCE_DELETE_PENDING) {
                    destVerified = true
                }
                if (s == ItemState.RUNNING || s == ItemState.VERIFYING || s == ItemState.PREFLIGHT || (s == ItemState.COMMITTING && !destVerified)) {
                    cleanupTemp(i)
                }
                val next = if (i.srcIsDir && (s == ItemState.RUNNING || s == ItemState.PREFLIGHT)) {
                    ItemState.QUEUED // folder resumes; its own created folder (finalKey) is reused, children keep their states
                } else {
                    StateMachine.reconcile(s, isMove, destVerified, sourcePresent)
                }
                save(i.copy(state = next.name, tempKey = if (next == ItemState.QUEUED) null else i.tempKey))
            }
            ops.updateOp(op.copy(state = BatchOutcome.INTERRUPTED.name, updatedAt = clock()))
            touched += op.id
        }
        return touched
    }

    /** Destination is "verified" only when the committed file exists and its full hash equals the recorded source hash. */
    private suspend fun verifyFinal(i: OperationItemEntity): Boolean {
        val hash = i.srcHash ?: return false
        val key = i.finalKey ?: run {
            // Crash between rename and recording finalKey: the temp entry is gone and a file named finalName exists.
            val tk = i.tempKey ?: return false
            val tempRef = NodeRef.fromKey(tk) ?: return false
            val pair = sourceAndBackend(tk) ?: return false
            if (pair.second.stat(tempRef) is StorageResult.Ok) return false
            val parentKey = parentOf(i) ?: return false
            val parentRef = NodeRef.fromKey(parentKey) ?: return false
            val found = (pair.second.findChild(parentRef, i.finalName ?: return false) as? StorageResult.Ok)?.value ?: return false
            if (found.name != i.finalName) return false
            save(i.copy(finalKey = found.ref.key()))
            found.ref.key()
        }
        val ref = NodeRef.fromKey(key) ?: return false
        val pair = sourceAndBackend(key) ?: return false
        return hashOf(pair.second, ref) == hash
    }

    private suspend fun parentOf(i: OperationItemEntity): String? =
        if (i.parentItemId == null) ops.get(i.opId)?.destKey else ops.item(i.parentItemId)?.finalKey

    companion object {
        const val MODE_ATOMIC = "ATOMIC"
        const val MODE_STREAM = "STREAM"
        const val TEMP_PREFIX = ".mofile-tmp-"
        private val PERMANENT_PROBLEMS = setOf(ItemProblem.INSIDE_SELF.name, ItemProblem.SAME_FOLDER.name, ItemProblem.UNKNOWN_RELATION.name)

        fun tempName(itemId: String, finalName: String): String {
            val prefix = TEMP_PREFIX + itemId.take(8) + "-"
            val sb = StringBuilder(prefix)
            var bytes = prefix.toByteArray().size
            for (ch in finalName) {
                val n = ch.toString().toByteArray().size
                if (bytes + n > 250) break
                sb.append(ch); bytes += n
            }
            return sb.toString()
        }
    }
}
