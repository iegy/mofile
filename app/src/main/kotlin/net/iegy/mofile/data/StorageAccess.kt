package net.iegy.mofile.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings as SysSettings
import androidx.core.content.ContextCompat
import net.iegy.mofile.BuildConfig
import java.io.File

/** [label] is null for the phone's own storage, which the app names in its own language. */
data class Volume(val path: String, val label: String?, val removable: Boolean)

/** All-files / legacy access for the "full" flavor. The scoped flavor always answers false. */
class StorageAccess(private val context: Context) {
    val fullFlavor: Boolean get() = BuildConfig.FULL_ACCESS

    fun allFilesGranted(): Boolean {
        if (!fullFlavor) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** API 30+: the system page for this app's "All files access" switch. */
    fun allFilesSettingsIntent(): Intent? {
        if (!fullFlavor || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return Intent(SysSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
    }

    fun fallbackAllFilesIntent(): Intent? {
        if (!fullFlavor || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return Intent(SysSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    }

    /** Mounted shared-storage volumes (internal + SD/USB), used only when local access is granted. */
    fun volumes(): List<Volume> {
        val out = ArrayList<Volume>()
        val sm = context.getSystemService(StorageManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && sm != null) {
            for (v in sm.storageVolumes) {
                if (v.state != Environment.MEDIA_MOUNTED) continue
                val dir = v.directory ?: continue
                out += Volume(dir.absolutePath, if (v.isPrimary) null else v.getDescription(context), v.isRemovable)
            }
        } else {
            @Suppress("DEPRECATION")
            val primary = Environment.getExternalStorageDirectory()
            out += Volume(primary.absolutePath, null, false)
            // Secondary volumes: app-specific dirs reveal their mount roots.
            context.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { f ->
                val root = f.absolutePath.substringBefore("/Android/")
                if (File(root).canRead()) out += Volume(root, File(root).name, true)
            }
        }
        return out.distinctBy { it.path }
    }
}
