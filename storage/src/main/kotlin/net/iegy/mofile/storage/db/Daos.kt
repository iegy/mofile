package net.iegy.mofile.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources ORDER BY createdAt, id")
    fun observeAll(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources ORDER BY createdAt, id")
    suspend fun all(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE id = :id")
    suspend fun get(id: String): SourceEntity?

    @Query("SELECT * FROM sources WHERE `grant` = :grant ORDER BY createdAt, id LIMIT 1")
    suspend fun byGrant(grant: String): SourceEntity?

    @Upsert
    suspend fun upsert(s: SourceEntity)

    // onResume and the permission result may register the same volume concurrently.
    @Transaction
    suspend fun register(candidate: SourceEntity): SourceEntity {
        val current = byGrant(candidate.grant)
        val row = current?.let { candidate.copy(id = it.id, createdAt = it.createdAt) } ?: candidate
        upsert(row)
        return row
    }

    @Query("UPDATE sources SET accessState = :state, lastChecked = :now WHERE id = :id")
    suspend fun setState(id: String, state: String, now: Long)

    @Query("DELETE FROM sources WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface BasketDao {
    @Query("SELECT * FROM basket_items WHERE collectionId = :collection ORDER BY position")
    fun observe(collection: String = BasketItemEntity.BASKET): Flow<List<BasketItemEntity>>

    @Query("SELECT * FROM basket_items WHERE collectionId = :collection ORDER BY position")
    suspend fun items(collection: String = BasketItemEntity.BASKET): List<BasketItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(items: List<BasketItemEntity>): List<Long>

    @Query("SELECT COALESCE(MAX(position), 0) FROM basket_items WHERE collectionId = :collection")
    suspend fun maxPosition(collection: String = BasketItemEntity.BASKET): Long

    @Query("DELETE FROM basket_items WHERE collectionId = :collection AND refKey IN (:keys)")
    suspend fun remove(keys: List<String>, collection: String = BasketItemEntity.BASKET)

    @Query("DELETE FROM basket_items WHERE collectionId = :collection")
    suspend fun clear(collection: String = BasketItemEntity.BASKET)

    @Query("UPDATE basket_items SET state = :state WHERE collectionId = :collection AND refKey = :key")
    suspend fun setState(key: String, state: String, collection: String = BasketItemEntity.BASKET)

    @Query("UPDATE basket_items SET refKey = :newKey, sourceId = :sourceId, name = :newName, state = 'OK' WHERE collectionId = :collection AND refKey = :oldKey")
    suspend fun retarget(oldKey: String, newKey: String, newName: String, sourceId: String, collection: String = BasketItemEntity.BASKET)

    @Query("DELETE FROM basket_items WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: String)

    @Query("SELECT * FROM collections ORDER BY createdAt DESC")
    fun observeCollections(): Flow<List<CollectionEntity>>

    @Upsert
    suspend fun upsertCollection(c: CollectionEntity)

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun deleteCollection(id: String)
}

@Dao
interface FilterDao {
    @Query("SELECT * FROM saved_filters ORDER BY pinned DESC, lastUsed DESC")
    fun observe(): Flow<List<SavedFilterEntity>>

    @Insert
    suspend fun insert(f: SavedFilterEntity): Long

    @Query("UPDATE saved_filters SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE saved_filters SET lastUsed = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long)

    @Query("DELETE FROM saved_filters WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM saved_filters")
    suspend fun clear()
}

@Dao
interface DestinationDao {
    @Query("SELECT * FROM destination_history ORDER BY lastUsed DESC LIMIT 200")
    suspend fun all(): List<DestinationHistoryEntity>

    @Query("SELECT * FROM destination_history WHERE destKey = :destKey AND category = :category")
    suspend fun get(destKey: String, category: String): DestinationHistoryEntity?

    @Upsert
    suspend fun upsert(e: DestinationHistoryEntity)

    @Query("DELETE FROM destination_history")
    suspend fun clear()

    @Query("DELETE FROM destination_history WHERE destKey LIKE :sourcePrefix || '%'")
    suspend fun deleteForSource(sourcePrefix: String)

    @Query("SELECT * FROM pinned ORDER BY createdAt")
    fun observePinned(): Flow<List<PinnedEntity>>

    @Query("SELECT * FROM pinned ORDER BY createdAt")
    suspend fun pinned(): List<PinnedEntity>

    @Upsert
    suspend fun pin(p: PinnedEntity)

    @Query("DELETE FROM pinned WHERE refKey = :refKey")
    suspend fun unpin(refKey: String)

    @Query("DELETE FROM pinned WHERE sourceId = :sourceId")
    suspend fun unpinSource(sourceId: String)
}

@Dao
interface OperationDao {
    @Query("SELECT * FROM operations ORDER BY createdAt DESC LIMIT 100")
    fun observe(): Flow<List<OperationEntity>>

    @Query("SELECT * FROM operations WHERE id = :id")
    fun observeOne(id: String): Flow<OperationEntity?>

    @Query("SELECT * FROM operations WHERE id = :id")
    suspend fun get(id: String): OperationEntity?

    @Query("SELECT * FROM operations WHERE state IN ('RUNNING') ORDER BY createdAt")
    suspend fun runnable(): List<OperationEntity>

    @Query("SELECT * FROM operation_items WHERE opId = :opId ORDER BY position")
    fun observeItems(opId: String): Flow<List<OperationItemEntity>>

    @Query("SELECT * FROM operation_items WHERE opId = :opId ORDER BY position")
    suspend fun items(opId: String): List<OperationItemEntity>

    @Query("SELECT * FROM operation_items WHERE id = :id")
    suspend fun item(id: String): OperationItemEntity?

    @Insert
    suspend fun insertOp(op: OperationEntity)

    @Insert
    suspend fun insertItems(items: List<OperationItemEntity>)

    @Upsert
    suspend fun updateOp(op: OperationEntity)

    @Upsert
    suspend fun updateItem(item: OperationItemEntity)

    @Query("SELECT COUNT(*) FROM operations WHERE state IN ('RUNNING','WAITING_FOR_USER')")
    fun observeActiveCount(): Flow<Int>

    @Query("DELETE FROM operations WHERE state NOT IN ('RUNNING','WAITING_FOR_USER','INTERRUPTED')")
    suspend fun clearFinishedOps()

    @Query("DELETE FROM operation_items WHERE opId NOT IN (SELECT id FROM operations)")
    suspend fun clearOrphanItems()

    @Transaction
    suspend fun clearFinished() {
        clearFinishedOps()
        clearOrphanItems()
    }
}

@Dao
interface TrashDao {
    @Query("SELECT * FROM trash_records WHERE state = 'TRASHED' ORDER BY trashedAt DESC")
    fun observe(): Flow<List<TrashRecordEntity>>

    @Query("SELECT * FROM trash_records WHERE id = :id")
    suspend fun get(id: String): TrashRecordEntity?

    @Query("SELECT * FROM trash_records")
    suspend fun all(): List<TrashRecordEntity>

    @Query("SELECT * FROM trash_records WHERE sourceId = :sourceId AND state = 'TRASHED'")
    suspend fun forSource(sourceId: String): List<TrashRecordEntity>

    @Upsert
    suspend fun upsert(r: TrashRecordEntity)

    @Query("UPDATE trash_records SET state = :state WHERE id = :id")
    suspend fun setState(id: String, state: String)
}

data class IndexedChild(val refKey: String, val isDir: Boolean, val path: String)

@Dao
interface IndexDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<IndexedEntryEntity>)

    @Query("DELETE FROM index_entries WHERE sourceId = :sourceId AND generation != :generation")
    suspend fun deleteStale(sourceId: String, generation: Long)

    @Query("DELETE FROM index_entries WHERE sourceId = :sourceId")
    suspend fun deleteSource(sourceId: String)

    @Query("DELETE FROM index_entries")
    suspend fun clear()

    @Query("DELETE FROM index_entries WHERE refKey = :refKey")
    suspend fun deleteOne(refKey: String)

    @Query("SELECT refKey, isDir, path FROM index_entries WHERE parentKey = :parentKey")
    suspend fun children(parentKey: String): List<IndexedChild>

    // Follow exact parent keys, never LIKE patterns on user-controlled names. UNION breaks cycles.
    @Query("""
        DELETE FROM index_entries WHERE refKey IN (
            WITH RECURSIVE subtree(refKey) AS (
                SELECT refKey FROM index_entries WHERE refKey = :key
                UNION
                SELECT e.refKey FROM index_entries AS e JOIN subtree AS t ON e.parentKey = t.refKey
            )
            SELECT refKey FROM subtree
        )
    """)
    suspend fun deleteTree(key: String)

    @Query("SELECT * FROM index_entries WHERE refKey = :refKey")
    suspend fun one(refKey: String): IndexedEntryEntity?

    @Query("SELECT COUNT(*) FROM index_entries")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM index_entries WHERE sourceId IN (:ids)")
    fun observeCountFor(ids: List<String>): Flow<Int>

    @Query("SELECT COUNT(*) FROM index_entries WHERE sourceId = :sourceId")
    suspend fun countForSource(sourceId: String): Int

    /** Term prefilter with a bound parameter (never concatenated SQL). */
    @Query("SELECT * FROM index_entries WHERE searchKey LIKE '%' || :term || '%' ESCAPE '\\' AND sourceId IN (:sources) LIMIT :limit")
    suspend fun byTerm(term: String, sources: List<String>, limit: Int): List<IndexedEntryEntity>

    @Query("SELECT * FROM index_entries WHERE isDir = 0 AND sourceId IN (:sources) AND (:minModified IS NULL OR modified >= :minModified) ORDER BY modified DESC LIMIT :limit")
    suspend fun files(sources: List<String>, minModified: Long?, limit: Int): List<IndexedEntryEntity>

    @Query("SELECT * FROM index_entries WHERE isDir = 0 AND sourceId IN (:sources) ORDER BY modified DESC LIMIT :limit")
    fun observeRecent(sources: List<String>, limit: Int): Flow<List<IndexedEntryEntity>>

    @Query("SELECT refKey, sourceId, path, name, size, modified, isDir FROM index_entries WHERE sourceId IN (:ids)")
    fun reportCursor(ids: List<String>): android.database.Cursor

    @Query("""
        SELECT refKey, size, modified FROM index_entries
        WHERE sourceId IN (:ids) AND isDir = 0 AND size >= :minBytes AND size IN (
            SELECT size FROM index_entries WHERE sourceId IN (:ids) AND isDir = 0 AND size >= :minBytes
            GROUP BY size HAVING COUNT(*) > 1
        ) ORDER BY size DESC, refKey
    """)
    fun duplicateCursor(ids: List<String>, minBytes: Long): android.database.Cursor

    @Query("SELECT * FROM index_entries WHERE refKey IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<IndexedEntryEntity>

    @Query("SELECT * FROM index_entries WHERE isDir = 0 AND sourceId = :sourceId")
    suspend fun filesOfSource(sourceId: String): List<IndexedEntryEntity>

    /** Name, MIME and size of every indexed file, read row by row (no list of a whole device in memory). Call off the main thread. */
    @Query("SELECT name, mime, size FROM index_entries WHERE isDir = 0 AND sourceId IN (:sources)")
    fun fileStatsCursor(sources: List<String>): android.database.Cursor

    /** Largest indexed files first (uses the size index). */
    @Query("SELECT * FROM index_entries WHERE isDir = 0 AND sourceId IN (:sources) AND size >= :minBytes ORDER BY size DESC LIMIT :limit")
    suspend fun largest(sources: List<String>, minBytes: Long, limit: Int): List<IndexedEntryEntity>
}
