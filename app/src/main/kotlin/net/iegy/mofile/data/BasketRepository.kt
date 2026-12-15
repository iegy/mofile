package net.iegy.mofile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.basket.BasketLogic
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.storage.db.BasketItemEntity
import net.iegy.mofile.storage.db.CollectionEntity
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.MovedRef
import net.iegy.mofile.storage.repo.SourceRepository
import java.util.UUID

data class BasketAdd(val added: Int, val duplicates: Int, val nested: Int)

/** The basket keeps references only; it never copies bytes or reserves space. */
class BasketRepository(private val db: MoFileDatabase, private val sources: SourceRepository) {
    val items: Flow<List<BasketItemEntity>> = db.basket().observe()
    val collections: Flow<List<CollectionEntity>> = db.basket().observeCollections()

    suspend fun add(entries: List<Entry>): BasketAdd = withContext(Dispatchers.IO) {
        val existing = db.basket().items()
        val res = BasketLogic.add(existing.map { it.refKey }, entries.map { it.ref.key() })
        var pos = db.basket().maxPosition()
        val now = System.currentTimeMillis()
        val byKey = entries.associateBy { it.ref.key() }
        db.basket().insert(res.added.mapNotNull { k ->
            val e = byKey[k] ?: return@mapNotNull null
            BasketItemEntity(
                refKey = k, sourceId = e.ref.sourceId, name = e.name, isDir = e.isDirectory, size = e.size,
                mime = e.mime, modified = e.modified, addedAt = now, position = ++pos,
            )
        })
        val nested = nestedKeys(db.basket().items().map { it.refKey })
        BasketAdd(res.added.size, res.duplicates.size, nested.size)
    }

    suspend fun remove(keys: List<String>) = db.basket().remove(keys)
    suspend fun clear() = db.basket().clear()

    private suspend fun ancestorsOf(key: String): List<String>? {
        val ref = NodeRef.fromKey(key) ?: return null
        val s = sources.get(ref.sourceId) ?: return null
        return sources.backend(s).ancestors(ref)?.drop(1)?.map { it.key() }
    }

    /** Items that are inside another selected folder (executed once, through the folder). */
    suspend fun nestedKeys(keys: List<String>): Set<String> = withContext(Dispatchers.IO) {
        val anc = keys.associateWith { ancestorsOf(it) }
        BasketLogic.nestedItems(keys) { anc[it] }
    }

    /** Re-check availability: missing, unavailable (revoked/unmounted) or changed since added. */
    suspend fun revalidate(): List<BasketItemEntity> = withContext(Dispatchers.IO) {
        for (it in db.basket().items()) {
            val ref = NodeRef.fromKey(it.refKey) ?: continue
            val s = sources.get(ref.sourceId)
            val state = when {
                s == null -> "UNAVAILABLE"
                sources.checkAccess(s) != AccessState.GRANTED -> "UNAVAILABLE"
                else -> when (val r = sources.backend(s).stat(ref)) {
                    is StorageResult.Ok -> {
                        val e = r.value
                        if (!it.isDir && ((it.size != null && e.size != null && it.size != e.size) || (it.modified != null && e.modified != null && it.modified != e.modified))) "CHANGED" else "OK"
                    }
                    else -> "MISSING"
                }
            }
            if (state != it.state) db.basket().setState(it.refKey, state)
        }
        db.basket().items()
    }

    /** Refs that can run now, with nested children removed. */
    suspend fun executable(): List<NodeRef> {
        val ok = revalidate().filter { it.state == "OK" || it.state == "CHANGED" }.map { it.refKey }
        val nested = nestedKeys(ok)
        return ok.filter { it !in nested }.mapNotNull { NodeRef.fromKey(it) }
    }

    /** After a move, point successful items at their new location. */
    suspend fun retarget(moved: List<MovedRef>) = moved.forEach {
        val ref = NodeRef.fromKey(it.newKey) ?: return@forEach
        db.basket().retarget(it.oldKey, it.newKey, it.newName, ref.sourceId)
    }

    suspend fun saveAsCollection(name: String): String = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        db.basket().upsertCollection(CollectionEntity(id, name, System.currentTimeMillis()))
        val items = db.basket().items()
        db.basket().insert(items.map { it.copy(id = 0, collectionId = id) })
        id
    }

    suspend fun loadCollection(id: String) = withContext(Dispatchers.IO) {
        val items = db.basket().items(id)
        val existing = db.basket().items().map { it.refKey }.toSet()
        var pos = db.basket().maxPosition()
        db.basket().insert(items.filter { it.refKey !in existing }.map { it.copy(id = 0, collectionId = BasketItemEntity.BASKET, position = ++pos) })
    }

    suspend fun deleteCollection(id: String) = withContext(Dispatchers.IO) {
        db.basket().clear(id)
        db.basket().deleteCollection(id)
    }
}
