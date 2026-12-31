package net.iegy.mofile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.util.safeAdd
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.MoFileDatabase

data class CategoryStat(val count: Int, val bytes: Long)

/** Numbers for the home screen, all read from the local name index (no file content is opened). */
class HomeData(private val db: MoFileDatabase) {

    /** Count and total size per category over the given places. Streams rows so a whole phone never sits in memory. */
    suspend fun categoryStats(sourceIds: List<String>): Map<Category, CategoryStat> = withContext(Dispatchers.IO) {
        if (sourceIds.isEmpty()) return@withContext emptyMap()
        val counts = IntArray(Category.entries.size)
        val bytes = LongArray(Category.entries.size)
        db.index().fileStatsCursor(sourceIds).use { cur ->
            while (cur.moveToNext()) {
                val name = cur.getString(0) ?: continue
                val mime = if (cur.isNull(1)) null else cur.getString(1)
                val size = if (cur.isNull(2)) 0L else cur.getLong(2)
                val i = FileNames.category(name, mime, false).ordinal
                counts[i]++
                bytes[i] = safeAdd(bytes[i], size)
            }
        }
        Category.entries.associateWith { CategoryStat(counts[it.ordinal], bytes[it.ordinal]) }
    }

    suspend fun largest(sourceIds: List<String>, minBytes: Long, limit: Int = 300): List<IndexedEntryEntity> =
        if (sourceIds.isEmpty()) emptyList() else db.index().largest(sourceIds, minBytes, limit)
}
