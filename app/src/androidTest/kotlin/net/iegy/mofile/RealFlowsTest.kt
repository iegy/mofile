package net.iegy.mofile

import android.app.LocaleManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.os.LocaleList
import android.util.Log
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import net.iegy.mofile.DeviceSupport.app
import net.iegy.mofile.DeviceSupport.c
import net.iegy.mofile.DeviceSupport.inst
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.data.AppLanguage
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.screens.BrowserVm
import net.iegy.mofile.ui.syncLocalRoots
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * The owner's own flows, driven through the real screens the way a person does it: long-press, the ⋮ menu,
 * the dialog, the confirm button. Runs inside the real internal-storage source (not a test-only root),
 * on a phone-size window and on a wide two-pane window, and times a large folder.
 * Timings and screenshots go to Android/data/<package>/files/screens/real-*.
 */
@RunWith(AndroidJUnit4::class)
class RealFlowsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val outDir by lazy { File(app.getExternalFilesDir(null), "screens").apply { mkdirs() } }
    private val log = StringBuilder()
    private var dir: File? = null

    @Before fun setUp() {
        assumeTrue("full flavor only: needs the internal storage source", BuildConfig.FULL_ACCESS)
        DeviceSupport.grantNotifications()
        DeviceSupport.grantAllFiles()
        c.settings.update { it.copy(accessChoiceMade = true, twoPane = true, language = AppLanguage.ENGLISH) }
        if (Build.VERSION.SDK_INT >= 33) inst.runOnMainSync {
            app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("en")
        }
    }

    @After fun tearDown() {
        if (!BuildConfig.FULL_ACCESS) return
        DeviceSupport.shell("wm size reset"); DeviceSupport.shell("wm density reset")
        c.settings.update { it.copy(language = AppLanguage.SYSTEM) }
        if (Build.VERSION.SDK_INT >= 33) inst.runOnMainSync {
            app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.getEmptyLocaleList()
        }
        dir?.deleteRecursively()
        File(outDir, "real-log-${System.currentTimeMillis()}.txt").writeText(log.toString())
    }

    private fun note(s: String) { Log.i("RealFlows", s); log.append(s).append('\n') }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        File(outDir, "real-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun seed(): Pair<File, (File) -> NodeRef> {
        val root = runBlocking { c.syncLocalRoots() }.firstOrNull() ?: error("no internal storage source")
        val d = File(Environment.getExternalStorageDirectory(), "MoFileReal-" + System.nanoTime()).apply { mkdirs() }
        dir = d
        File(d, "notes.md").writeText("# notes\n")
        File(d, "Report 2024.txt").writeText("report ".repeat(1000))
        val photos = File(d, "Photos").apply { mkdirs() }
        repeat(12) { i -> pic(File(photos, "IMG_%04d.jpg".format(i)), Color.rgb(20 * i, 120, 200)) }
        return d to { f: File -> NodeRef(root.id, f.absolutePath) }
    }

    private fun pic(f: File, color: Int) {
        val b = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        Canvas(b).drawColor(color)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, Routes.BROWSE))

    private fun pane(s: ActivityScenario<MainActivity>, i: Int): BrowserVm {
        lateinit var vm: BrowserVm
        s.onActivity { vm = ViewModelProvider(it)["pane$i", BrowserVm::class.java] }
        return vm
    }

    private fun waitFor(what: String, ms: Long = 15_000, ok: () -> Boolean): Long {
        val t0 = System.currentTimeMillis()
        while (!ok()) {
            if (System.currentTimeMillis() - t0 > ms) { shot("timeout-" + what.replace(Regex("[^a-z0-9]+"), "-")); throw AssertionError("timed out after ${ms}ms: $what") }
            Thread.sleep(50)
        }
        return System.currentTimeMillis() - t0
    }

    private fun str(id: Int) = app.getString(id)

    /** Long-press a row by its visible name, open ⋮, pick [item]. */
    private fun menuOn(name: String, item: Int) {
        compose.onNodeWithText(name, useUnmergedTree = false).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(str(R.string.more))[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(item)).performClick()
        compose.waitForIdle()
    }

    private fun confirmDialog(newText: String?, button: Int) {
        if (newText != null) compose.onNode(hasSetTextAction()).performTextReplacement(newText)
        compose.onAllNodes(hasText(str(button)) and hasClickAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
    }

    private fun renameAndZip(tag: String) {
        val (d, ref) = seed()
        launch().use { sc ->
            val vm = pane(sc, 0)
            inst.runOnMainSync { vm.open(ref(d)) }
            note("[$tag] open folder: ${waitFor("list shown") { compose.onAllNodesWithText("notes.md").fetchSemanticsNodes().isNotEmpty() }}ms")
            shot("$tag-0-folder")

            // Rename one file the way a person does.
            menuOn("notes.md", R.string.rename)
            shot("$tag-1-rename-dialog")
            confirmDialog("renamed notes.md", R.string.rename)
            note("[$tag] rename on disk: ${waitFor("renamed file on disk") { File(d, "renamed notes.md").exists() }}ms")
            assertTrue(!File(d, "notes.md").exists())
            note("[$tag] rename shown: ${waitFor("renamed row shown") { compose.onAllNodesWithText("renamed notes.md").fetchSemanticsNodes().isNotEmpty() }}ms")

            // Rename a second time right away (stale entries are a classic failure).
            menuOn("renamed notes.md", R.string.rename)
            confirmDialog("again.md", R.string.rename)
            note("[$tag] second rename: ${waitFor("second rename on disk") { File(d, "again.md").exists() }}ms")

            // Compress a folder.
            menuOn("Photos", R.string.zip_create)
            shot("$tag-2-zip-dialog")
            confirmDialog(null, R.string.create)
            note("[$tag] zip on disk: ${waitFor("Photos.zip on disk", 30_000) { File(d, "Photos.zip").exists() }}ms")
            ZipFile(File(d, "Photos.zip")).use { z -> assertEquals(12, z.entries().toList().count { !it.isDirectory }) }
            assertTrue("no temp file left", d.listFiles()!!.none { it.name.startsWith(".mofile-tmp") })
            waitFor("zip row shown") { compose.onAllNodesWithText("Photos.zip").fetchSemanticsNodes().isNotEmpty() }

            // Compress two files together.
            compose.onNodeWithText("Report 2024.txt").performTouchInput { longClick() }
            compose.onNodeWithText("again.md").performClick()
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription(str(R.string.more))[0].performClick()
            compose.onNodeWithText(str(R.string.zip_create)).performClick()
            compose.waitForIdle()
            confirmDialog("two.zip", R.string.create)
            note("[$tag] zip of two files: ${waitFor("two.zip on disk", 30_000) { File(d, "two.zip").exists() }}ms")
            shot("$tag-3-after")
        }
    }

    @Test fun phone_renameAndZipThroughTheMenus() = renameAndZip("phone")

    @Test fun tablet_renameAndZipThroughTheMenus() {
        DeviceSupport.shell("wm size 1600x2560"); DeviceSupport.shell("wm density 320")
        Thread.sleep(1500)
        renameAndZip("tablet")
    }

    @Test fun tabletLandscapeTwoPanes_renameAndZip() {
        DeviceSupport.shell("wm size 2560x1600"); DeviceSupport.shell("wm density 320")
        Thread.sleep(1500)
        renameAndZip("tablet2p")
    }

    /** A folder of 3000 files (300 of them pictures): time to show it and frame stats while flinging. */
    @Test fun largeFolder_opensAndScrolls() {
        val (d, ref) = seed()
        val big = File(d, "Big").apply { mkdirs() }
        val t0 = System.currentTimeMillis()
        repeat(300) { i -> pic(File(big, "photo_%04d.jpg".format(i)), Color.rgb(i % 255, 80, 160)) }
        repeat(2700) { i -> File(big, "file_%04d.txt".format(i)).writeText("x$i") }
        note("[big] seeded in ${System.currentTimeMillis() - t0}ms")
        DeviceSupport.shell("dumpsys gfxinfo ${app.packageName} reset")
        launch().use { sc ->
            val vm = pane(sc, 0)
            val t1 = System.currentTimeMillis()
            inst.runOnMainSync { vm.open(ref(big)) }
            waitFor("big list shown", 30_000) { !vm.state.value.loading && vm.state.value.entries.size >= 3000 }
            note("[big] listed 3000 entries in ${System.currentTimeMillis() - t1}ms")
            waitFor("first row") { compose.onAllNodesWithText("file_0000.txt").fetchSemanticsNodes().isNotEmpty() }
            note("[big] first row visible after ${System.currentTimeMillis() - t1}ms")
            val list = compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction())[0]
            repeat(12) { list.performTouchInput { swipeUp(durationMillis = 120) } }
            repeat(6) { list.performTouchInput { swipeDown(durationMillis = 120) } }
            compose.waitForIdle()
            shot("big-scrolled")
            list.performScrollToIndex(0)
            compose.waitForIdle()
            // Rename inside the big folder too.
            val t2 = System.currentTimeMillis()
            menuOn("file_0000.txt", R.string.rename)
            confirmDialog("first.txt", R.string.rename)
            waitFor("big rename on disk") { File(big, "first.txt").exists() }
            note("[big] rename in big folder: ${System.currentTimeMillis() - t2}ms")
        }
        val gfx = DeviceSupport.shell("dumpsys gfxinfo ${app.packageName}")
        val summary = gfx.lines().filter { l -> listOf("Total frames", "Janky frames", "percentile", "Slow UI", "Frame deadline missed").any { it in l } }.take(12)
        note("[big] gfxinfo:\n" + summary.joinToString("\n"))
    }
}
