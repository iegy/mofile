package net.iegy.mofile

import android.app.Application
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.iegy.mofile.data.BasketRepository
import net.iegy.mofile.data.FileActions
import net.iegy.mofile.data.GatedDestinationDao
import net.iegy.mofile.data.Indexer
import net.iegy.mofile.data.Settings
import net.iegy.mofile.data.StorageAccess
import net.iegy.mofile.ops.OpsController
import net.iegy.mofile.ui.UiBus
import net.iegy.mofile.storage.db.MoFileDatabase
import net.iegy.mofile.storage.engine.OperationEngine
import net.iegy.mofile.storage.engine.TrashManager
import net.iegy.mofile.storage.repo.SourceRepository

/** Manual dependency container (no DI framework; the graph is small). */
class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = Settings(app)
    val db: MoFileDatabase = MoFileDatabase.build(app)
    val access = StorageAccess(app)
    val sources = SourceRepository(
        resolver = app.contentResolver,
        db = db,
        localAccessGranted = { access.allFilesGranted() },
        onScopeWiped = { id -> scopeWiped(id) },
    )
    val destinations = GatedDestinationDao(db.destinations()) { settings.current.learnDestinations }
    val engine = OperationEngine(sources, db.operations(), destinations)
    val trash = TrashManager(sources, db.trash(), db.operations(), engine)
    val basket = BasketRepository(db, sources)
    val indexer = Indexer(db, sources, scope)
    val vault = net.iegy.mofile.data.VaultControl(app, this, scope)
    val actions = FileActions(app, sources, engine, vault)
    val ops = OpsController(app, this)

    val ui = UiBus()
    /** Free space is checked against the archive's own sizes first, so the limit only stops absurd ones. */
    private val zipLimits = net.iegy.mofile.core.zip.ZipLimits(maxTotalBytes = 256L * net.iegy.mofile.core.util.Units.GIB)
    val zipTools = net.iegy.mofile.storage.engine.ZipTools(sources, zipLimits)
    val archiveTools = net.iegy.mofile.storage.engine.ArchiveTools(sources, zipTools, zipLimits)
    val archives = net.iegy.mofile.data.ArchiveJobs(scope, zipTools, archiveTools)
    val renameTools = net.iegy.mofile.data.RenameTools(sources, engine)
    val spaceTools = net.iegy.mofile.data.SpaceTools(db, sources)
    val home = net.iegy.mofile.data.HomeData(db)

    init {
        // Reconcile operations interrupted by process death; nothing is resumed automatically.
        scope.launch { runCatching { engine.recover() } }
        scope.launch { runCatching { trash.reconcile() } }
    }

    private fun scopeWiped(id: String) {
        indexer.cancel(id)
        wipeImageCache()
    }

    fun wipeImageCache() {
        val loader = SingletonImageLoader.get(app)
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
    }
}
