package net.iegy.mofile.storage.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.storage.backend.LocalBackend
import net.iegy.mofile.storage.db.DestinationDao
import net.iegy.mofile.storage.db.DestinationHistoryEntity
import net.iegy.mofile.storage.db.OperationDao
import net.iegy.mofile.storage.db.OperationEntity
import net.iegy.mofile.storage.db.OperationItemEntity
import net.iegy.mofile.storage.db.PinnedEntity
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class FakeOps : OperationDao {
    val opsMap = LinkedHashMap<String, OperationEntity>()
    val itemsMap = LinkedHashMap<String, OperationItemEntity>()
    private val tick = MutableStateFlow(0)
    private fun bump() { tick.value++ }

    override fun observe(): Flow<List<OperationEntity>> = tick.map { opsMap.values.toList() }
    override fun observeOne(id: String): Flow<OperationEntity?> = tick.map { opsMap[id] }
    override suspend fun get(id: String) = opsMap[id]
    override suspend fun runnable() = opsMap.values.filter { it.state == "RUNNING" }
    override fun observeItems(opId: String): Flow<List<OperationItemEntity>> = tick.map { itemsSorted(opId) }
    private fun itemsSorted(opId: String) = itemsMap.values.filter { it.opId == opId }.sortedWith(compareBy({ it.position }))
    override suspend fun items(opId: String) = itemsSorted(opId)
    override suspend fun children(parentId: String) = itemsMap.values.filter { it.parentItemId == parentId }.sortedBy { it.position }
    override suspend fun item(id: String) = itemsMap[id]
    override suspend fun insertOp(op: OperationEntity) { opsMap[op.id] = op; bump() }
    override suspend fun insertItems(items: List<OperationItemEntity>) { items.forEach { itemsMap[it.id] = it }; bump() }
    override suspend fun updateOp(op: OperationEntity) { opsMap[op.id] = op; bump() }
    var itemWrites = 0
    override suspend fun updateItem(item: OperationItemEntity) { itemWrites++; itemsMap[item.id] = item; bump() }
    override fun observeActiveCount(): Flow<Int> = tick.map { opsMap.values.count { it.state == "RUNNING" } }
    override suspend fun clearFinishedOps() {}
    override suspend fun clearOrphanItems() {}
}

class FakeDest : DestinationDao {
    val rows = ArrayList<DestinationHistoryEntity>()
    override suspend fun all() = rows.toList()
    override suspend fun get(destKey: String, category: String) = rows.firstOrNull { it.destKey == destKey && it.category == category }
    override suspend fun upsert(e: DestinationHistoryEntity) { rows.removeAll { it.destKey == e.destKey && it.category == e.category }; rows += e }
    override suspend fun clear() = rows.clear()
    override suspend fun deleteForSource(sourcePrefix: String) { rows.removeAll { it.destKey.startsWith(sourcePrefix) } }
    override fun observePinned(): Flow<List<PinnedEntity>> = MutableStateFlow(emptyList())
    override suspend fun pinned(): List<PinnedEntity> = emptyList()
    override suspend fun pin(p: PinnedEntity) {}
    override suspend fun unpin(refKey: String) {}
    override suspend fun unpinSource(sourceId: String) {}
}

/** Wraps a backend to inject faults. */
open class FaultyBackend(val inner: StorageBackend) : StorageBackend by inner {
    var failWriteAfter: Long = -1
    var mutateSourceOnRead: File? = null
    var free: Long? = null
    var freeOverride = false
    var renameUnsupported = false
    var syncResult: StorageResult<Unit>? = null
    val calls = ArrayList<String>()
    var lists = 0
    /** Runs just before a rename, to play a competing app. */
    var beforeRename: ((String) -> Unit)? = null
    /** Runs when a file is opened for reading (used to hold a copy in the middle). */
    var onRead: (() -> Unit)? = null

    override fun list(dir: NodeRef): StorageResult<List<Entry>> { lists++; return inner.list(dir) }
    override fun sync(ref: NodeRef): StorageResult<Unit> { calls += "sync"; return syncResult ?: inner.sync(ref) }
    override fun delete(ref: NodeRef): StorageResult<Unit> { calls += "delete"; return inner.delete(ref) }

    override fun openWrite(ref: NodeRef): StorageResult<OutputStream> {
        val r = inner.openWrite(ref)
        if (r !is StorageResult.Ok || failWriteAfter < 0) return r
        val limit = failWriteAfter
        return StorageResult.Ok(object : FilterOutputStream(r.value) {
            var n = 0L
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (n + len > limit) throw IOException("EIO: device removed")
                out.write(b, off, len); n += len
            }
            override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
        })
    }

    override fun openRead(ref: NodeRef): StorageResult<InputStream> {
        onRead?.invoke()
        val r = inner.openRead(ref)
        val f = mutateSourceOnRead
        if (r !is StorageResult.Ok || f == null || File(ref.id).absolutePath != f.absolutePath) return r
        return StorageResult.Ok(object : FilterInputStream(r.value) {
            override fun close() {
                super.close()
                f.appendText("changed!")
                f.setLastModified(f.lastModified() + 5000)
            }
        })
    }

    override fun freeSpace(ref: NodeRef): Long? = if (freeOverride) free else inner.freeSpace(ref)

    override fun rename(ref: NodeRef, newName: String): StorageResult<Entry> {
        if (renameUnsupported) return StorageResult.Unsupported("rename")
        beforeRename?.let { beforeRename = null; it(newName) }
        return inner.rename(ref, newName)
    }
}

class TestSources(val roots: Map<String, File>) : SourceAccess {
    val backends = HashMap<String, FaultyBackend>()
    val denied = HashSet<String>()
    fun src(id: String) = Source(id, SourceKind.LOCAL_FS, id, roots.getValue(id).absolutePath, roots.getValue(id).absolutePath, AccessState.GRANTED, 0)
    override suspend fun source(id: String): Source? = if (id in roots) src(id) else null
    override fun backendFor(source: Source): StorageBackend =
        backends.getOrPut(source.id) { FaultyBackend(LocalBackend(source.id, source.grant)) }
    fun backend(id: String): FaultyBackend = backendFor(src(id)) as FaultyBackend
    override suspend fun accessOf(source: Source) = if (source.id in denied) AccessState.REVOKED else AccessState.GRANTED
    override fun writable(source: Source) = true
    fun ref(id: String, f: File) = NodeRef(id, f.absolutePath)
}

@Suppress("unused")
private val unusedCode = ErrorCode.UNKNOWN
