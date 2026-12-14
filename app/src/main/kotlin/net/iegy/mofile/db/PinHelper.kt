package net.iegy.mofile.db

import net.iegy.mofile.AppContainer
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.storage.db.PinnedEntity

object PinHelper {
    suspend fun pin(c: AppContainer, e: Entry) {
        c.db.destinations().pin(PinnedEntity(e.ref.key(), e.ref.sourceId, e.name, System.currentTimeMillis()))
    }
}
