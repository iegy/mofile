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
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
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
import net.iegy.mofile.data.EditLoad
import net.iegy.mofile.data.SaveOutcome
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.screens.BrowserVm
import net.iegy.mofile.ui.screens.TabsVm
import net.iegy.mofile.ui.syncLocalRoots
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        c.ui.clip.value = null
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
        s.onActivity { vm = if (i == 0) ViewModelProvider(it)["tabs", TabsVm::class.java].current else ViewModelProvider(it)["pane$i", BrowserVm::class.java] }
        return vm
    }
    private fun tabs(s: ActivityScenario<MainActivity>): TabsVm {
        lateinit var vm: TabsVm
        s.onActivity { vm = ViewModelProvider(it)["tabs", TabsVm::class.java] }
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
        compose.onNodeWithText(str(item)).performScrollTo().performClick()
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
            compose.onNodeWithText(str(R.string.zip_create)).performScrollTo().performClick()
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

    /** The compose rule owns the clock: delays and animations in the app stand still unless the test moves it. */
    private fun pump(ms: Long) { repeat((ms / 100).toInt()) { compose.mainClock.advanceTimeBy(100); Thread.sleep(100) }; compose.waitForIdle() }
    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
    private fun textOf(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().firstOrNull()
        ?.config?.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString("") { it.text } ?: ""
    private fun swipeNext() { compose.onNodeWithTag("viewer_pager").performTouchInput { swipeLeft() }; compose.waitForIdle() }

    /** Pictures by swiping, a video that really plays with its subtitles, a song, a PDF, old Arabic text, and Trash from the viewer. */
    @Test fun viewer_showsEveryKind() {
        val (d, ref) = seed()
        val m = File(d, "Media").apply { mkdirs() }
        // Everything that gets tapped sorts first, above the bottom bar of this small screen.
        pic(File(m, "a1.jpg"), Color.RED); pic(File(m, "a2.jpg"), Color.BLUE)
        for (n in listOf("clip.mp4", "song.m4a")) inst.context.assets.open(n).use { i -> File(m, if (n == "clip.mp4") "b1.mp4" else "a3.m4a").outputStream().use { i.copyTo(it) } }
        File(m, "b1.ar.srt").writeText("1\n00:00:00,000 --> 00:00:30,000\nترجمة عربية\n")
        File(m, "a4.txt").writeBytes("نص عربي قديم من ويندوز".toByteArray(java.nio.charset.Charset.forName("windows-1256")))
        android.graphics.pdf.PdfDocument().run {
            repeat(5) { i ->
                val p = startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
                p.canvas.drawText("Page ${i + 1}", 80f, 120f, android.graphics.Paint().apply { textSize = 48f }); finishPage(p)
            }
            File(m, "a6.pdf").outputStream().use { writeTo(it) }; close()
        }
        File(m, "a5.pdf").writeText("not a pdf")
        launch().use { sc ->
            val vm = pane(sc, 0)
            fun open(name: String) {
                inst.runOnMainSync { vm.open(ref(m)) }
                waitFor("list with $name") { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(name).performClick()
            }
            fun back() { sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

            open("a1.jpg")
            waitFor("first picture") { textOf("viewer_count") == "1 / 3" }
            shot("viewer-1-picture")
            compose.onNodeWithTag("viewer_pager").performTouchInput { doubleClick(center) }
            pump(1200); shot("viewer-2-zoomed")
            // Zoomed in, a drag moves the picture and does not turn the page.
            compose.onNodeWithTag("viewer_pager").performTouchInput { swipe(center, center - androidx.compose.ui.geometry.Offset(60f, 0f)) }
            compose.waitForIdle(); assertEquals("1 / 3", textOf("viewer_count"))
            compose.onNodeWithTag("viewer_pager").performTouchInput { doubleClick(center) }
            pump(1200)
            swipeNext(); waitFor("second picture") { textOf("viewer_count") == "2 / 3" }
            swipeNext(); waitFor("video page") { count("viewer_play") == 1 }
            assertEquals("a video reached by swiping waits", 0, count("player_time"))
            compose.onNodeWithTag("viewer_play").performClick()
            note("[viewer] video moving: ${waitFor("video plays") { pump(300); textOf("player_time") >= "0:01" }}ms")
            waitFor("subtitles") { pump(200); compose.onAllNodesWithText("ترجمة عربية").fetchSemanticsNodes().isNotEmpty() }
            shot("viewer-3-video")
            back(); waitFor("back in the list") { count("viewer_pager") == 0 }

            open("a2.jpg"); waitFor("picture to delete") { textOf("viewer_count") == "2 / 3" }
            compose.onNodeWithTag("viewer_trash").performClick()
            waitFor("in the trash") { !File(m, "a2.jpg").exists() }
            waitFor("one fewer") { pump(200); textOf("viewer_count").endsWith("/ 2") }
            shot("viewer-4-trash")
            back(); waitFor("back again") { count("viewer_pager") == 0 }

            open("a3.m4a"); note("[viewer] song moving: ${waitFor("song plays") { pump(300); textOf("player_time") >= "0:01" }}ms")
            shot("viewer-5-song"); back()

            open("a6.pdf"); waitFor("pdf") { compose.onAllNodesWithText("1 / 5").fetchSemanticsNodes().isNotEmpty() }
            pump(800); shot("viewer-6-pdf")
            compose.onNodeWithTag("pdf").performTouchInput { swipeUp() }
            waitFor("later page") { pump(200); compose.onAllNodesWithText("1 / 5").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("pdf").performTouchInput { doubleClick(center) }
            pump(1200); shot("viewer-7-pdf-zoomed"); back()

            open("a5.pdf"); waitFor("says it can't") { compose.onAllNodesWithText(app.getString(R.string.pdf_cant_open)).fetchSemanticsNodes().isNotEmpty() }
            shot("viewer-8-broken"); back()

            open("a4.txt"); waitFor("old Arabic text") { compose.onAllNodesWithText("نص عربي قديم من ويندوز").fetchSemanticsNodes().isNotEmpty() }
            shot("viewer-9-text")
        }
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun shown(id: Int) = shown(str(id))
    private fun asset(name: String, to: File) = inst.context.assets.open(name).use { i -> to.outputStream().use { i.copyTo(it) } }
    private fun tapDialog(id: Int) = compose.onNode(hasText(str(id)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

    /** Two tabs, copy in one and paste in the other, then a clash that has to ask, then cut. */
    @Test fun tabsAndPaste() {
        val (d, ref) = seed()
        val to = File(d, "Photos")
        launch().use { sc ->
            val t = tabs(sc)
            inst.runOnMainSync { t.current.open(ref(d)) }
            waitFor("folder") { shown("notes.md") }
            assertEquals("one folder shows no tabs", 0, count("tab0"))
            menuOn("Photos", R.string.tab_open_in)
            waitFor("second tab") { count("tab1") == 1 && shown("IMG_0000.jpg") }
            assertEquals(1, t.tabs.value.index)
            compose.onNodeWithTag("tab0").performClick()
            waitFor("first tab again") { shown("notes.md") }

            compose.onNodeWithText("notes.md").performTouchInput { longClick() }
            compose.onNode(hasText(str(R.string.copy)) and hasClickAction()).performClick()
            waitFor("paste bar") { count("paste") == 1 }
            compose.onNodeWithTag("tab1").performClick()
            waitFor("target tab") { shown("IMG_0000.jpg") }
            shot("tabs-1-paste")
            compose.onNodeWithTag("paste").performClick()
            note("[tabs] pasted: ${waitFor("pasted file") { File(to, "notes.md").exists() }}ms")
            assertTrue("copy leaves the original", File(d, "notes.md").exists())
            waitFor("listed without leaving the folder") { pump(200); t.current.state.value.shown.any { it.name == "notes.md" } }
            shot("tabs-2-pasted")
            assertEquals(null, c.ui.clip.value)

            // The same name again: now there is something to decide, so it asks.
            compose.onNodeWithTag("tab0").performClick(); waitFor("first tab") { shown("Report 2024.txt") }
            compose.onNodeWithText("notes.md").performTouchInput { longClick() }
            compose.onNode(hasText(str(R.string.copy)) and hasClickAction()).performClick()
            compose.onNodeWithTag("tab1").performClick(); waitFor("tab 1") { shown("IMG_0000.jpg") }
            compose.onNodeWithTag("paste").performClick()
            waitFor("review") { shown(R.string.policy_keep_both) }
            sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }

            waitFor("back to tabs") { count("tab0") == 1 }
            compose.onNodeWithTag("tab0").performClick(); waitFor("tab 0") { shown("Report 2024.txt") }
            compose.onNodeWithText("Report 2024.txt").performTouchInput { longClick() }
            compose.onNode(hasText(str(R.string.cut)) and hasClickAction()).performClick()
            // Pasting where it already is changes nothing.
            compose.onNodeWithTag("paste").performClick(); pump(500); assertTrue(File(d, "Report 2024.txt").exists())
            compose.onNodeWithTag("tab1").performClick(); waitFor("tab 1 again") { shown("IMG_0000.jpg") }
            compose.onNodeWithTag("paste").performClick()
            waitFor("moved") { File(to, "Report 2024.txt").exists() && !File(d, "Report 2024.txt").exists() }

            sc.recreate()
            assertEquals("tabs survive", 2, tabs(sc).tabs.value.list.size)
            inst.runOnMainSync { tabs(sc).close(1) }
            waitFor("one left") { count("tab0") == 0 }
        }
    }

    @Test fun lockedArchives() {
        val (d, ref) = seed()
        val m = File(d, "Arc").apply { mkdirs() }
        for (n in listOf("rar5-hpsw.rar", "locked.7z", "rar3-vols.part1.rar", "rar3-vols.part2.rar", "rar3-vols.part3.rar")) asset(n, File(m, n))
        launch().use { sc ->
            inst.runOnMainSync { tabs(sc).current.open(ref(m)) }
            waitFor("archives") { shown("rar5-hpsw.rar") }
            compose.onNodeWithText("rar5-hpsw.rar").performClick()
            waitFor("asks") { count("password") == 1 }
            compose.onNodeWithTag("password").performTextReplacement("nope"); tapDialog(R.string.open)
            waitFor("says wrong") { pump(200); shown(R.string.err_password) }
            shot("archive-1-wrong")
            compose.onNodeWithTag("password").performTextReplacement("password"); tapDialog(R.string.open)
            note("[rar] opened: ${waitFor("names") { pump(200); shown("stest1.txt") }}ms")
            shot("archive-2-open")
            sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
        runBlocking {
            fun e(n: String) = runBlocking { (c.actions.stat(ref(File(m, n))) as net.iegy.mofile.core.backend.StorageResult.Ok).value }
            assertTrue(c.archiveTools.extract(e("locked.7z"), null, ref(m), "seven", {}, { false }, "password").ok)
            assertEquals("تقرير", File(m, "seven/مستندات/تقرير.txt").readText())
            assertTrue(c.archiveTools.extract(e("rar3-vols.part2.rar"), null, ref(m), "vols", {}, { false }).ok)
            assertEquals(205000L, File(m, "vols/vols/bigfile.txt").length())
        }
    }

    /** The whole life of a private file: in, seen inside, locked away, opened again and back to its place. */
    @Test fun vault_wholeStory() {
        val dirVault = File(Environment.getExternalStorageDirectory(), net.iegy.mofile.storage.vault.Vault.DIR)
        fun clean() { inst.runOnMainSync { c.vault.lock() }; dirVault.deleteRecursively(); File(app.filesDir, "vault-keys.mfk").delete(); c.vault.vault.refresh() }
        clean(); c.vault.setAutoLock(60)
        net.iegy.mofile.ui.SecureScreen.testing = true
        val (d, ref) = seed()
        val m = File(d, "Private").apply { mkdirs() }
        pic(File(m, "a1.jpg"), Color.MAGENTA); asset("clip.mp4", File(m, "a2.mp4")); File(m, "a3.txt").writeText("سر صغير\n")
        val before = m.listFiles()!!.associate { it.name to it.readBytes() }
        try {
            launch().use { sc ->
                fun back() { sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
                inst.runOnMainSync { tabs(sc).current.open(ref(m)) }
                waitFor("private files") { shown("a3.txt") }
                compose.onNodeWithText("a1.jpg").performTouchInput { longClick() }
                compose.onNodeWithText("a2.mp4").performClick()
                menuOn("a3.txt", R.string.vault_move_in)
                waitFor("create screen") { count("password_new") == 1 }
                shot("vault-1-create")
                compose.onNodeWithTag("password_new").performTextReplacement("short")
                assertTrue(shown(app.getString(R.string.vault_password_short, 8)))
                compose.onNodeWithTag("password_new").performTextReplacement("sesame 2026")
                compose.onNodeWithTag("password_again").performTextReplacement("sesame 2026")
                compose.onNodeWithTag("password_set").performScrollTo().performClick()
                note("[vault] created: ${waitFor("recovery key", 60_000) { pump(200); count("recovery_code") == 1 }}ms")
                val code = textOf("recovery_code").replace("\n", "-")
                shot("vault-2-recovery")
                compose.onNodeWithTag("recovery_kept").performScrollTo().performClick()
                compose.onNodeWithTag("recovery_done").performScrollTo().performClick()
                waitFor("asks before moving") { pump(200); shown(R.string.vault_add) }
                shot("vault-3-confirm")
                assertEquals("nothing moved yet", 3, m.listFiles()!!.size)
                tapDialog(R.string.vault_add)
                note("[vault] moved in: ${waitFor("originals gone", 60_000) { m.listFiles()!!.isEmpty() }}ms")
                waitFor("listed inside") { pump(200); shown("a1.jpg") && c.vault.job.value == null }
                pump(1000); shot("vault-4-inside")
                assertEquals(3, dirVault.listFiles()!!.count { it.name.endsWith(".mfv") })

                compose.onNodeWithText("a1.jpg").performClick()
                waitFor("picture from the vault") { textOf("viewer_count").endsWith("/ 2") }
                pump(1000); shot("vault-5-picture")
                back(); waitFor("inside again") { shown("a2.mp4") }
                compose.onNodeWithText("a2.mp4").performClick()
                note("[vault] video moving: ${waitFor("video from the vault plays", 30_000) { pump(300); textOf("player_time") >= "0:01" }}ms")
                shot("vault-6-video"); back()
                waitFor("inside once more") { shown("a3.txt") }

                // Other apps get the real bytes, but only while it is open.
                val e = c.vault.vault.items.value.first { it.meta.name == "a2.mp4" }.let { c.vault.entry(it) }
                val uri = runBlocking { c.actions.contentUri(e) }!!
                assertTrue(app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.contentEquals(before.getValue("a2.mp4")))
                compose.onNodeWithTag("vault_lock").performClick()
                waitFor("locked") { pump(200); count("vault_password") == 1 }
                assertTrue(runCatching { app.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.isFailure)
                shot("vault-7-locked")
                compose.onNodeWithTag("vault_password").performTextReplacement("wrong one"); compose.onNodeWithTag("vault_open").performClick()
                waitFor("refused", 60_000) { pump(200); shown(R.string.err_password) }
                compose.onNodeWithTag("vault_password").performTextReplacement("sesame ٢٠٢٦"); compose.onNodeWithTag("vault_open").performClick()
                note("[vault] opened: ${waitFor("open again", 60_000) { pump(200); shown("a1.jpg") }}ms")

                // Leaving MoFile locks it. The recovery key opens it too.
                c.vault.setAutoLock(0)
                sc.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                waitFor("locks when left") { c.vault.vault.state.value == net.iegy.mofile.storage.vault.Vault.State.LOCKED }
                sc.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                assertEquals(net.iegy.mofile.data.Unlock.OPEN, runBlocking { c.vault.recover(code) })

                waitFor("inside after recovery") { pump(200); shown("a1.jpg") }
                compose.onNodeWithText("a1.jpg").performTouchInput { longClick() }
                compose.onNodeWithText("a2.mp4").performClick(); compose.onNodeWithText("a3.txt").performClick()
                compose.onNodeWithText(str(R.string.vault_take_out)).performClick()
                waitFor("where to") { shown(R.string.vault_out_back) }
                compose.onNodeWithText(str(R.string.vault_out_back)).performClick()
                waitFor("all back", 60_000) { m.listFiles()!!.count { !it.name.startsWith(".") } == 3 && c.vault.job.value == null }
                for ((n, b) in before) assertTrue(n, File(m, n).readBytes().contentEquals(b))
            }
            // Outside tests nothing can photograph these screens.
            net.iegy.mofile.ui.SecureScreen.testing = false
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, Routes.VAULT)).use { sc ->
                waitFor("vault screen") { count("vault_password") == 1 || c.vault.vault.state.value == net.iegy.mofile.storage.vault.Vault.State.OPEN }
                pump(500)
                sc.onActivity { assertTrue(it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0) }
            }
        } finally { net.iegy.mofile.ui.SecureScreen.testing = false; clean() }
    }

    /** Open a text file, tap Edit, change it, save; then leave with unsaved changes and discard. */
    @Test fun editor_editSaveAndDiscard() {
        val (d, ref) = seed()
        val f = File(d, "Report 2024.txt")
        launch().use { sc ->
            val vm = pane(sc, 0)
            inst.runOnMainSync { vm.open(ref(d)) }
            waitFor("list shown") { compose.onAllNodesWithText("Report 2024.txt").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Report 2024.txt").performClick()
            note("[editor] edit offered: ${waitFor("edit button") { compose.onAllNodes(hasTestTag("viewer_edit")).fetchSemanticsNodes().isNotEmpty() }}ms")
            compose.onNodeWithTag("viewer_edit").performClick()
            note("[editor] text loaded: ${waitFor("editor field") { compose.onAllNodes(hasTestTag("editor_field")).fetchSemanticsNodes().isNotEmpty() }}ms")
            compose.onNodeWithTag("editor_field").performTextReplacement("سطر عربي\nsecond line\n")
            compose.waitForIdle()
            shot("editor-1-typed")
            compose.onNodeWithTag("editor_save").performClick()
            note("[editor] saved on disk: ${waitFor("saved text on disk") { f.readText() == "سطر عربي\nsecond line\n" }}ms")
            assertTrue("no temp file left", d.listFiles()!!.none { it.name.endsWith(".mofile-edit") })

            // Unsaved changes: Back asks first; Discard leaves the file as it was.
            compose.onNodeWithTag("editor_field").performTextReplacement("not saved")
            compose.waitForIdle()
            compose.onNodeWithContentDescription(str(R.string.back)).performClick()
            waitFor("leave dialog") { compose.onAllNodesWithText(str(R.string.editor_leave_title)).fetchSemanticsNodes().isNotEmpty() }
            shot("editor-2-leave-dialog")
            compose.onNode(hasText(str(R.string.editor_discard)) and hasAnyAncestor(isDialog())).performClick()
            compose.waitForIdle()
            assertEquals("سطر عربي\nsecond line\n", f.readText())
        }
    }

    /** The editor's file rules on real storage: BOM kept, binary refused, a file changed elsewhere is not overwritten silently. */
    @Test fun editor_fileRules() = runBlocking {
        val (d, ref) = seed()
        val bomFile = File(d, "bom.txt").apply { writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hello".toByteArray()) }
        val r = c.actions.loadForEdit(ref(bomFile)) as EditLoad.Ok
        assertEquals("hello", r.text)
        assertTrue(r.bom)
        assertEquals(SaveOutcome.SAVED, c.actions.saveText(ref(bomFile), "hi", r.bom, r.modified))
        val b = bomFile.readBytes()
        assertEquals(listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'h'.code.toByte(), 'i'.code.toByte()), b.toList())

        val bin = File(d, "data.txt").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00)) }
        assertEquals(EditLoad.NotText, c.actions.loadForEdit(ref(bin)))

        val g = File(d, "shared.txt").apply { writeText("v1") }
        val opened = c.actions.loadForEdit(ref(g)) as EditLoad.Ok
        g.writeText("v2 from another app"); g.setLastModified((opened.modified ?: 0L) + 5_000)
        assertEquals(SaveOutcome.CHANGED, c.actions.saveText(ref(g), "mine", false, opened.modified))
        assertEquals("v2 from another app", g.readText())
        assertEquals(SaveOutcome.SAVED, c.actions.saveText(ref(g), "mine", false, opened.modified, force = true))
        assertEquals("mine", g.readText())
        note("[editor] file rules ok")
    }

    /** Large files screen: the seeded 120 MB file is listed, selected and moved to the trash from there. */
    @Test fun largeFiles_listSelectAndTrash() {
        val (d, _) = seed()
        val big = File(d, "old-phone-backup.bin")
        java.io.RandomAccessFile(big, "rw").use { it.setLength(120L * 1024 * 1024) }
        val root = runBlocking { c.syncLocalRoots() }.first()
        // A scan already under way may have passed this folder before the file existed: let it end, then scan again.
        waitFor("earlier scan ended", 120_000) { c.indexer.state.value[root.id]?.running != true }
        val t0 = System.currentTimeMillis()
        c.indexer.scan(root.id, force = true)
        waitFor("index finished", 120_000) { c.indexer.state.value[root.id]?.let { !it.running && (it.finishedAt ?: 0) >= t0 } == true }
        note("[large] index finished in ${System.currentTimeMillis() - t0}ms")
        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, Routes.LARGE)).use {
            note("[large] listed: ${waitFor("big file listed", 30_000) { compose.onAllNodesWithText(big.name).fetchSemanticsNodes().isNotEmpty() }}ms")
            compose.onNodeWithText(big.name).performTouchInput { longClick() }
            compose.waitForIdle()
            shot("large-1-selected")
            compose.onAllNodes(hasText(str(R.string.to_trash)) and hasClickAction())[0].performClick()
            waitFor("confirm dialog") { compose.onAllNodes(hasText(str(R.string.to_trash)) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(str(R.string.to_trash)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            note("[large] trashed: ${waitFor("file left its folder", 30_000) { !big.exists() }}ms")
            assertFalse(big.exists())
            shot("large-2-after")
        }
    }
}
