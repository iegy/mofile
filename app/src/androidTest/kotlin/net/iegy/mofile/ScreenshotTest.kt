package net.iegy.mofile

import android.app.LocaleManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Environment
import android.os.LocaleList
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.iegy.mofile.DeviceSupport.app
import net.iegy.mofile.DeviceSupport.c
import net.iegy.mofile.DeviceSupport.inst
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.data.AppLanguage
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.syncLocalRoots
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Opens the main screens in English and Arabic and saves real screenshots (emulator) to
 * Android/data/<package>/files/screens. Uses only a synthetic MoFileDemo folder that it creates.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val outDir by lazy { File(app.getExternalFilesDir(null), "screens").apply { mkdirs() } }
    private var demo: File? = null
    private var demoSourceId: String? = null

    @Test fun captureMainScreens() = runBlocking {
        DeviceSupport.grantNotifications()
        val full = BuildConfig.FULL_ACCESS
        if (full) seedDemo()
        try {
            for (lang in listOf("en", "ar")) {
                setLanguage(lang)
                c.settings.update { it.copy(accessChoiceMade = false) }
                shot(lang, "01-access", null)
                c.settings.update { it.copy(accessChoiceMade = true) }
                shot(lang, "02-home", null)
                if (full) {
                    shot(lang, "03-space", Routes.SPACE)
                    c.ui.searchText.value = "pdf"
                    shot(lang, "04-search", Routes.SEARCH)
                    shot(lang, "05-basket", Routes.BASKET)
                    shot(lang, "06-trash", Routes.TRASH)
                    shot(lang, "11-large-files", Routes.LARGE)
                    shot(lang, "12-favorites", Routes.FAVORITES)
                }
                shot(lang, "07-settings", Routes.SETTINGS)
                shot(lang, "08-about", Routes.ABOUT)
                if (full) {
                    // Compact window: the quick switch button names the folder shown just before.
                    shotPanes(lang, "09-quick-switch", wide = false)
                    // Wide window (1280dp): two panes, each in its own folder; the left one is active.
                    shotPanes(lang, "10-two-panes", wide = true)
                }
            }
        } finally {
            setLanguage(null)
            demo?.let { d -> c.basket.clear(); d.deleteRecursively() }
        }
        assertTrue(outDir.listFiles()!!.isNotEmpty())
    }

    private suspend fun setLanguage(lang: String?) {
        c.settings.update { it.copy(language = when (lang) { "ar" -> AppLanguage.ARABIC; "en" -> AppLanguage.ENGLISH; else -> AppLanguage.SYSTEM }) }
        if (Build.VERSION.SDK_INT >= 33) {
            inst.runOnMainSync {
                app.getSystemService(LocaleManager::class.java).applicationLocales =
                    if (lang == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(lang)
            }
        }
        delay(500)
    }

    private suspend fun shotPanes(lang: String, name: String, wide: Boolean) {
        val d = demo ?: return
        val id = demoSourceId ?: return
        fun ref(p: String) = NodeRef(id, File(d, p).absolutePath)
        if (wide) { DeviceSupport.shell("wm size 1280x800"); DeviceSupport.shell("wm density 160"); delay(1500) }
        try {
            val intent = Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, Routes.BROWSE)
            ActivityScenario.launch<MainActivity>(intent).use { sc ->
                delay(1500)
                sc.onActivity { a ->
                    val vp = androidx.lifecycle.ViewModelProvider(a)
                    val left = vp["tabs", net.iegy.mofile.ui.screens.TabsVm::class.java].current
                    val right = vp["pane1", net.iegy.mofile.ui.screens.BrowserVm::class.java]
                    left.open(ref("Documents"))
                    if (wide) right.open(ref("Pictures/Trip"))
                }
                delay(1500)
                sc.onActivity { a ->
                    val left = androidx.lifecycle.ViewModelProvider(a)["tabs", net.iegy.mofile.ui.screens.TabsVm::class.java].current
                    left.open(ref(if (wide) "Download" else "Pictures/Trip"))
                }
                delay(2500)
                inst.waitForIdleSync()
                val bmp = inst.uiAutomation.takeScreenshot() ?: return
                File(outDir, "${DeviceSupport.flavor}-$lang-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally {
            if (wide) { DeviceSupport.shell("wm size reset"); DeviceSupport.shell("wm density reset"); delay(1500) }
        }
    }

    private suspend fun shot(lang: String, name: String, route: String?) {
        val intent = Intent(app, MainActivity::class.java)
        route?.let { intent.putExtra(MainActivity.EXTRA_ROUTE, it) }
        ActivityScenario.launch<MainActivity>(intent).use {
            delay(3000)
            inst.waitForIdleSync()
            val bmp = inst.uiAutomation.takeScreenshot() ?: return
            File(outDir, "${DeviceSupport.flavor}-$lang-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Synthetic files only: pictures drawn here, small documents, a ZIP and exact duplicates. */
    private suspend fun seedDemo() {
        DeviceSupport.grantAllFiles()
        val d = File(Environment.getExternalStorageDirectory(), "MoFileDemo").apply { deleteRecursively(); mkdirs() }
        demo = d
        fun pic(path: String, color: Int) = File(d, path).apply {
            parentFile!!.mkdirs()
            val b = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { drawColor(color); drawCircle(240f, 160f, 90f, Paint().apply { this.color = Color.WHITE }) }
            outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
        pic("Pictures/Trip/beach.png", Color.rgb(0, 150, 200))
        pic("Pictures/Trip/sunset.png", Color.rgb(230, 120, 40))
        pic("Pictures/Family/garden.png", Color.rgb(60, 160, 80))
        File(d, "Pictures/Trip/beach.png").copyTo(File(d, "Download/beach copy.png"))
        File(d, "Pictures/Trip/beach.png").copyTo(File(d, "Backup/beach.png"))
        fun txt(path: String, text: String) = File(d, path).apply { parentFile!!.mkdirs(); writeText(text) }
        txt("Documents/Invoice 2026.pdf", "%PDF-1.4 demo")
        txt("Documents/تقرير المشروع.pdf", "%PDF-1.4 demo")
        txt("Documents/notes.txt", "MoFile demo notes")
        txt("Download/old-notes.txt", "to be trashed")
        File(d, "Download/big-video.bin").outputStream().use { o -> val buf = ByteArray(1 shl 20); repeat(24) { o.write(buf) } }
        // Large files without writing their bytes (sparse), for the large-files screen.
        File(d, "Backup").mkdirs()
        java.io.RandomAccessFile(File(d, "Backup/old-phone.bin"), "rw").use { it.setLength(1_400L * 1024 * 1024) }
        java.io.RandomAccessFile(File(d, "Download/system-image.iso"), "rw").use { it.setLength(620L * 1024 * 1024) }
        java.io.RandomAccessFile(File(d, "Download/lecture-recording.bin"), "rw").use { it.setLength(180L * 1024 * 1024) }
        ZipOutputStream(File(d, "Download/photos.zip").outputStream()).use { z ->
            listOf("a.txt", "b/c.txt").forEach { z.putNextEntry(ZipEntry(it)); z.write(it.toByteArray()); z.closeEntry() }
        }
        c.syncLocalRoots()
        val src = c.sources.all().first { it.kind == SourceKind.LOCAL_FS }
        demoSourceId = src.id
        withTimeoutOrNull(60_000) { while (c.indexer.state.value[src.id]?.running == true) delay(300) }
        val t0 = System.currentTimeMillis()
        c.indexer.scan(src.id, force = true)
        withTimeoutOrNull(60_000) { while (c.indexer.state.value[src.id]?.let { !it.running && (it.finishedAt ?: 0) >= t0 } != true) delay(300) }
        fun ref(path: String) = NodeRef(src.id, File(d, path).absolutePath)
        c.basket.clear()
        listOf("Pictures/Trip/beach.png", "Documents/Invoice 2026.pdf", "Download/photos.zip").forEach { p ->
            (c.actions.stat(ref(p)) as? net.iegy.mofile.core.backend.StorageResult.Ok)?.let { c.basket.add(listOf(it.value)) }
        }
        c.trash.trash(listOf(ref("Download/old-notes.txt")))
        for ((p, label) in listOf("Documents" to "Documents", "Pictures/Trip" to "Trip")) {
            c.db.destinations().pin(net.iegy.mofile.storage.db.PinnedEntity(ref(p).key(), src.id, label, System.currentTimeMillis()))
        }
    }
}
