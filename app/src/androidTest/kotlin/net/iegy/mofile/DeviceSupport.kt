package net.iegy.mofile

import android.Manifest
import android.app.Instrumentation
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry

/** Helpers shared by the on-device tests. Test data lives only in folders the tests create and delete. */
object DeviceSupport {
    val inst: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app: MoFileApp get() = ApplicationProvider.getApplicationContext()
    val c: AppContainer get() = app.container
    val flavor: String get() = if (BuildConfig.FULL_ACCESS) "full" else "scoped"

    fun shell(cmd: String): String {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    /** Full flavor only: allow shared-storage access the same way a user would in system settings. */
    fun grantAllFiles() {
        val pkg = app.packageName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) shell("appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow")
        else {
            inst.uiAutomation.grantRuntimePermission(pkg, Manifest.permission.READ_EXTERNAL_STORAGE)
            inst.uiAutomation.grantRuntimePermission(pkg, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    fun grantNotifications() {
        if (Build.VERSION.SDK_INT >= 33) inst.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }
}
