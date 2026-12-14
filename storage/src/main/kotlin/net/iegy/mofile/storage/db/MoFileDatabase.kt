package net.iegy.mofile.storage.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        SourceEntity::class, BasketItemEntity::class, CollectionEntity::class, SavedFilterEntity::class,
        DestinationHistoryEntity::class, PinnedEntity::class, OperationEntity::class, OperationItemEntity::class,
        TrashRecordEntity::class, IndexedEntryEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MoFileDatabase : RoomDatabase() {
    abstract fun sources(): SourceDao
    abstract fun basket(): BasketDao
    abstract fun filters(): FilterDao
    abstract fun destinations(): DestinationDao
    abstract fun operations(): OperationDao
    abstract fun trash(): TrashDao
    abstract fun index(): IndexDao

    companion object {
        const val NAME = "mofile.db"

        /** Explicit migrations only. No fallbackToDestructiveMigration: user history, trash records and basket must survive updates. */
        val MIGRATIONS = arrayOf<androidx.room.migration.Migration>()

        fun build(context: Context): MoFileDatabase =
            Room.databaseBuilder(context.applicationContext, MoFileDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
