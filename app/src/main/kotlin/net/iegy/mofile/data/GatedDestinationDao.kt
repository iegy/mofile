package net.iegy.mofile.data

import net.iegy.mofile.storage.db.DestinationDao
import net.iegy.mofile.storage.db.DestinationHistoryEntity

/** Destination learning can be switched off in Settings; pinned shortcuts are unaffected. */
class GatedDestinationDao(private val d: DestinationDao, private val enabled: () -> Boolean) : DestinationDao by d {
    override suspend fun upsert(e: DestinationHistoryEntity) {
        if (enabled()) d.upsert(e)
    }
}
