package net.iegy.mofile.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.util.Locales

/** Adds every storage volume as a local source while the full flavor holds all-files access. */
suspend fun AppContainer.syncLocalRoots(): List<Source> {
    if (!access.fullFlavor || !access.allFilesGranted()) return emptyList()
    val own = Locales.wrap(app, settings.current.language).getString(R.string.internal_storage)
    return access.volumes().mapNotNull { sources.ensureLocalRoot(it.path, it.label ?: own) }
}

/** SAF folder picker. Keeps only the flags the system actually granted. */
@Composable
fun rememberFolderPicker(onAdded: (Source) -> Unit = {}): () -> Unit {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r: ActivityResult ->
        val uri = r.data?.data
        if (r.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        val flags = r.data?.flags ?: 0
        scope.launch {
            when (val res = c.sources.addTree(uri, flags)) {
                is StorageResult.Ok -> {
                    c.settings.update { it.copy(accessChoiceMade = true) }
                    c.indexer.scan(res.value.id)
                    c.trash.importSidecars(res.value.id)
                    onAdded(res.value)
                }
                else -> c.ui.message.value = ctx.getString(R.string.err_add_folder)
            }
        }
    }
    return {
        launcher.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            ),
        )
    }
}

/** Full flavor only: opens the system all-files screen (API 30+) or asks for legacy storage permission (API 26-29). */
@Composable
fun rememberAllFilesRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun finish() = scope.launch {
        val ok = c.access.allFilesGranted()
        if (ok) {
            c.settings.update { it.copy(accessChoiceMade = true) }
            c.syncLocalRoots().forEach { c.indexer.scan(it.id); c.trash.importSidecars(it.id) }
        }
        onResult(ok)
    }
    val settingsLauncher: ManagedActivityResultLauncher<Intent, ActivityResult> =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { finish() }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finish() }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val i = c.access.allFilesSettingsIntent() ?: c.access.fallbackAllFilesIntent()
            if (i != null) {
                try { settingsLauncher.launch(i) } catch (_: Exception) {
                    c.access.fallbackAllFilesIntent()?.let { f -> runCatching { settingsLauncher.launch(f) } }
                }
            } else c.ui.message.value = ctx.getString(R.string.err_all_files_screen)
        } else {
            permLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }
}

/** Opens one file without granting folder access (ACTION_OPEN_DOCUMENT), then hands it to another app. */
@Composable
fun rememberSingleFileOpener(): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val mime = ctx.contentResolver.getType(uri) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { ctx.startActivity(Intent.createChooser(view, ctx.getString(R.string.open_with))) }
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
