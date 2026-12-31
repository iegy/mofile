package net.iegy.mofile.storage.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val label: String,
    /** tree uri (SAF) or absolute root path (local) */
    val grant: String,
    val rootId: String,
    val accessState: String,
    val lastChecked: Long,
    val createdAt: Long,
)

@Entity(
    tableName = "basket_items",
    indices = [Index(value = ["collectionId", "refKey"], unique = true)],
)
data class BasketItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val collectionId: String = BASKET,
    val refKey: String,
    val sourceId: String,
    val name: String,
    val isDir: Boolean,
    val size: Long?,
    val mime: String?,
    val modified: Long?,
    val addedAt: Long,
    /** OK, MISSING, UNAVAILABLE, CHANGED */
    val state: String = "OK",
    val position: Long,
) {
    companion object { const val BASKET = "basket" }
}

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(tableName = "saved_filters")
data class SavedFilterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val query: String,
    val schemaVersion: Int,
    val pinned: Boolean,
    val createdAt: Long,
    val lastUsed: Long,
)

@Entity(
    tableName = "destination_history",
    indices = [Index(value = ["destKey", "category"], unique = true)],
)
data class DestinationHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val destKey: String,
    val label: String,
    val category: String,
    val count: Int,
    val lastUsed: Long,
)

@Entity(tableName = "pinned")
data class PinnedEntity(
    @PrimaryKey val refKey: String,
    val sourceId: String,
    val label: String,
    val createdAt: Long,
)

@Entity(tableName = "operations")
data class OperationEntity(
    @PrimaryKey val id: String,
    val kind: String,
    /** BatchOutcome name */
    val state: String,
    val destKey: String?,
    val destLabel: String?,
    val policy: String,
    val verifyFull: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val totalItems: Int,
    val doneItems: Int,
    val totalBytes: Long?,
    val doneBytes: Long,
    val summary: String?,
)

@Entity(
    tableName = "operation_items",
    indices = [Index("opId"), Index(value = ["opId", "position"]), Index("parentItemId")],
)
data class OperationItemEntity(
    @PrimaryKey val id: String,
    val opId: String,
    val position: Int,
    /** id of the directory item whose created folder is this item's destination parent; null = op destination */
    val parentItemId: String?,
    val srcKey: String,
    val srcName: String,
    val srcSize: Long?,
    val srcModified: Long?,
    val srcIsDir: Boolean,
    /** "ATOMIC" (provider move/rename), "STREAM" (copy, verify, then delete for move) */
    val mode: String,
    val itemPolicy: String?,
    val tempName: String?,
    val tempKey: String?,
    val finalKey: String?,
    val finalName: String?,
    val srcHash: String?,
    val state: String,
    val bytes: Long,
    val errorCode: String?,
    val errorDetail: String?,
    val updatedAt: Long,
)

@Entity(tableName = "trash_records", indices = [Index("sourceId")])
data class TrashRecordEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val originalParentKey: String,
    val originalParentLabel: String,
    val originalName: String,
    val trashedKey: String,
    /** MOFILE_TRASH */
    val mechanism: String,
    val trashedAt: Long,
    val expiresAt: Long?,
    val size: Long?,
    val isDir: Boolean,
    /** TRASHED, RESTORED, DELETED, MISSING */
    val state: String,
)

@Entity(
    tableName = "index_entries",
    indices = [Index("sourceId"), Index("searchKey"), Index("parentKey"), Index("modified"), Index("size")],
)
data class IndexedEntryEntity(
    @PrimaryKey val refKey: String,
    val sourceId: String,
    val parentKey: String?,
    @ColumnInfo(name = "name") val originalName: String,
    val searchKey: String,
    val mime: String?,
    val size: Long?,
    val modified: Long?,
    val isDir: Boolean,
    /** display path from the source root, e.g. "Music/Rec/a.m4a" (not an identity) */
    val path: String,
    val generation: Long,
)
