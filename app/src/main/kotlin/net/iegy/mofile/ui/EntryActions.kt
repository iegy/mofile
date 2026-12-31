package net.iegy.mofile.ui

import android.content.Context
import android.content.Intent
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.db.PinHelper
import net.iegy.mofile.storage.engine.ArchiveTools
import net.iegy.mofile.storage.engine.TrashOutcome
import net.iegy.mofile.storage.engine.RestoreOutcome

/** Plain-language text for a name validation key returned by FileActions.nameProblem. */
fun nameError(ctx: Context, key: String?): String? = when (key) {
    null -> null
    "exists" -> ctx.getString(R.string.name_exists)
    "empty" -> ctx.getString(R.string.name_empty)
    "reserved" -> ctx.getString(R.string.name_reserved)
    "forbidden_char" -> ctx.getString(R.string.name_forbidden)
    "too_long" -> ctx.getString(R.string.name_too_long)
    "trailing_space" -> ctx.getString(R.string.name_trailing_space)
    else -> ctx.getString(R.string.err_unavailable)
}

fun errorText(ctx: Context, code: ErrorCode?): String = ctx.getString(
    when (code) {
        ErrorCode.NOT_FOUND -> R.string.err_not_found
        ErrorCode.ACCESS_DENIED -> R.string.err_access
        ErrorCode.NO_SPACE -> R.string.err_no_space
        ErrorCode.ALREADY_EXISTS -> R.string.name_exists
        ErrorCode.INVALID_NAME -> R.string.name_forbidden
        ErrorCode.CANCELLED -> R.string.err_cancelled
        ErrorCode.UNAVAILABLE -> R.string.err_unavailable
        ErrorCode.SOURCE_CHANGED -> R.string.err_source_changed
        ErrorCode.VERIFY_FAILED -> R.string.err_verify
        ErrorCode.TARGET_INSIDE_SOURCE -> R.string.err_inside_self
        ErrorCode.TOO_LARGE -> R.string.err_too_large
        ErrorCode.PASSWORD -> R.string.err_password
        ErrorCode.PART_MISSING -> R.string.err_part_missing
        ErrorCode.IO, ErrorCode.UNKNOWN, null -> R.string.err_io
    },
)

/** Folder → browse, archive → archive view, anything else → viewer. [around] is the list it was tapped in. */
fun AppContainer.openEntry(nav: NavHostController, e: Entry, around: List<Entry> = emptyList(), browse: (Entry) -> Unit) {
    when {
        e.isDirectory -> browse(e)
        ArchiveTools.kind(e.name) != null -> { ui.zipPassword.value = null; ui.zipPasswordWrong.value = false; ui.zip.value = e; nav.navigate(Routes.ZIP) }
        else -> { ui.viewerList.value = around; ui.viewer.value = e; nav.navigate(Routes.VIEWER) }
    }
}

suspend fun AppContainer.shareEntries(ctx: Context, entries: List<Entry>) {
    val files = entries.filter { !it.isDirectory }
    if (files.isEmpty()) { ui.message.value = ctx.getString(R.string.share_files_only); return }
    val items = files.mapNotNull { e -> actions.contentUri(e)?.let { e to it } }
    if (items.isEmpty()) { ui.message.value = ctx.getString(R.string.err_unavailable); return }
    val i = Intent.createChooser(actions.shareIntent(items), ctx.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(i) }.onFailure { ui.message.value = ctx.getString(R.string.err_no_app) }
}

/** Jisr (the owner's transfer app) receives files through the standard share intents. MoFile itself never uses the network. */
const val JISR_PACKAGE = "net.iegy.jisr"

fun isJisrInstalled(ctx: Context): Boolean =
    runCatching { ctx.packageManager.getPackageInfo(JISR_PACKAGE, 0); true }.getOrDefault(false)

/** Hands the selected files straight to Jisr (no chooser). Folders are skipped: Jisr takes files. */
suspend fun AppContainer.sendToJisr(ctx: Context, entries: List<Entry>) {
    if (!isJisrInstalled(ctx)) { ui.message.value = ctx.getString(R.string.jisr_missing); return }
    val files = entries.filter { !it.isDirectory }
    if (files.isEmpty()) { ui.message.value = ctx.getString(R.string.jisr_files_only); return }
    val items = files.mapNotNull { e -> actions.contentUri(e)?.let { e to it } }
    if (items.isEmpty()) { ui.message.value = ctx.getString(R.string.err_unavailable); return }
    val i = actions.shareIntent(items).setPackage(JISR_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(i) }.onFailure { ui.message.value = ctx.getString(R.string.jisr_missing); return }
    if (files.size < entries.size) ui.message.value = ctx.getString(R.string.jisr_folders_skipped)
}

suspend fun AppContainer.addToBasket(ctx: Context, entries: List<Entry>) {
    val r = basket.add(entries)
    ui.message.value = buildString {
        append(ctx.resources.getQuantityString(R.plurals.basket_added, r.added, r.added))
        if (r.duplicates > 0) append(" · ").append(ctx.resources.getQuantityString(R.plurals.basket_dupes, r.duplicates, r.duplicates))
        if (r.nested > 0) append(" · ").append(ctx.getString(R.string.basket_nested_note))
    }
}

/**
 * After a change made here: reload every open pane that shows one of these folders, and bring the index up to date in
 * the background so that nobody waits for it.
 */
fun AppContainer.foldersChanged(folders: Collection<NodeRef>) {
    val all = folders.distinct()
    if (all.isEmpty()) return
    ui.folderChanged(*all.toTypedArray())
    scope.launch { all.forEach { runCatching { indexer.refreshFolder(it) } } }
}

/**
 * Moves recoverable items to the app trash and offers Undo. Items that can't be recovered are returned so the
 * caller can ask separately for permanent deletion (never silently).
 */
suspend fun AppContainer.trashEntries(ctx: Context, entries: List<Entry>): List<Entry> {
    val (rec, notRec) = trash.classify(entries.map { it.ref })
    val notKeys = notRec.map { it.key() }.toSet()
    val results = if (rec.isEmpty()) emptyList() else trash.trash(rec)
    val trashed = results.filter { it.outcome == TrashOutcome.TRASHED }
    val fallback = results.filter { it.outcome == TrashOutcome.NOT_RECOVERABLE }.map { it.ref.key() }.toSet()
    val failed = results.count { it.outcome == TrashOutcome.FAILED }
    foldersChanged(entries.mapNotNull { it.parent })
    if (trashed.isNotEmpty()) {
        ui.undo.value = UndoRequest(
            ctx.resources.getQuantityString(R.plurals.trashed_n, trashed.size, trashed.size) + if (failed > 0) " · " + ctx.getString(R.string.some_failed, failed) else "",
            ctx.getString(R.string.undo),
        ) {
            val back = trashed.mapNotNull { it.recordId }.count { trash.restore(it).outcome == RestoreOutcome.RESTORED }
            foldersChanged(entries.mapNotNull { it.parent })
            ui.message.value = if (back == trashed.size) ctx.getString(R.string.restored) else ctx.getString(R.string.trash_restore_failed, trashed.size - back)
        }
    } else if (failed > 0) ui.message.value = ctx.getString(R.string.trash_failed, failed)
    return entries.filter { it.ref.key() in notKeys || it.ref.key() in fallback }
}

suspend fun AppContainer.deletePermanently(ctx: Context, entries: List<Entry>) {
    val r = trash.deleteNow(entries.map { it.ref })
    val failed = r.count { it.second != null }
    foldersChanged(entries.mapNotNull { it.parent })
    ui.message.value = if (failed == 0) ctx.resources.getQuantityString(R.plurals.deleted_n, r.size, r.size)
    else ctx.getString(R.string.delete_partial, r.size - failed, failed)
}

suspend fun AppContainer.pinFolder(ctx: Context, e: Entry) {
    PinHelper.pin(this, e)
    ui.message.value = ctx.getString(R.string.pinned)
}

suspend fun AppContainer.renameOne(ctx: Context, e: Entry, name: String): Boolean =
    when (val r = actions.rename(e.ref, name)) {
        is StorageResult.Ok -> { foldersChanged(listOfNotNull(e.parent)); true }
        is StorageResult.Failure -> { ui.message.value = errorText(ctx, r.code); false }
        is StorageResult.Unsupported -> { ui.message.value = ctx.getString(R.string.err_unsupported); false }
    }
