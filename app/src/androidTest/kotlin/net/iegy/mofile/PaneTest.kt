package net.iegy.mofile

import android.app.LocaleManager
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.LocaleList
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.iegy.mofile.DeviceSupport.app
import net.iegy.mofile.DeviceSupport.c
import net.iegy.mofile.DeviceSupport.inst
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.data.AppLanguage
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.screens.BrowserVm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * T20 (part): two panes from 840dp, independent history per pane, quick switch, state kept on rotation.
 * The window is made wide with `wm size`/`wm density` and always reset afterwards.
 */
@RunWith(AndroidJUnit4::class)
class PaneTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var root: File? = null
    private var src: Source? = null

    @Before fun setUp() {
        DeviceSupport.grantNotifications()
        c.settings.update { it.copy(accessChoiceMade = true, twoPane = true, language = AppLanguage.ENGLISH) }
        if (Build.VERSION.SDK_INT >= 33) inst.runOnMainSync {
            app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("en")
        }
    }

    @After fun tearDown() {
        narrow()
        c.settings.update { it.copy(twoPane = true, language = AppLanguage.SYSTEM) }
        if (Build.VERSION.SDK_INT >= 33) inst.runOnMainSync {
            app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.getEmptyLocaleList()
        }
        src?.let { s -> kotlinx.coroutines.runBlocking { c.sources.remove(s.id) } }
        root?.deleteRecursively()
    }

    private fun wide() { DeviceSupport.shell("wm size 1280x800"); DeviceSupport.shell("wm density 160"); Thread.sleep(1500) }
    private fun narrow() { DeviceSupport.shell("wm size reset"); DeviceSupport.shell("wm density reset"); Thread.sleep(1500) }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, Routes.BROWSE))

    private fun stateNodes(text: String) = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text))

    private fun paneCounts(s: ActivityScenario<MainActivity>, active: Int, other: Int) {
        var activeText = ""; var otherText = ""
        s.onActivity { activeText = it.getString(R.string.pane_active); otherText = it.getString(R.string.pane_inactive) }
        compose.waitForIdle()
        stateNodes(activeText).assertCountEquals(active)
        stateNodes(otherText).assertCountEquals(other)
    }

    private fun panes(s: ActivityScenario<MainActivity>): Pair<BrowserVm, BrowserVm> {
        lateinit var p: Pair<BrowserVm, BrowserVm>
        s.onActivity { a -> val vp = ViewModelProvider(a); p = vp["tabs", net.iegy.mofile.ui.screens.TabsVm::class.java].current to vp["pane1", BrowserVm::class.java] }
        return p
    }

    private fun waitUntil(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("timed out: $what"); Thread.sleep(100) }
        compose.waitForIdle()
    }

    @Test fun t20_twoPanesOnlyOnWideWindowsAndWhenTurnedOn() {
        wide()
        launch().use { paneCounts(it, active = 1, other = 1) }
        c.settings.update { it.copy(twoPane = false) }
        launch().use { paneCounts(it, active = 0, other = 0) }
        c.settings.update { it.copy(twoPane = true) }
        narrow()
        launch().use { paneCounts(it, active = 0, other = 0) }
    }

    @Test fun t20_independentHistoryQuickSwitchAndRotation() {
        assumeTrue("full flavor only: needs real folders", BuildConfig.FULL_ACCESS)
        DeviceSupport.grantAllFiles()
        val r = File(Environment.getExternalStorageDirectory(), "MoFileDeviceTest-" + System.nanoTime()).apply { mkdirs() }
        root = r
        listOf("Alpha", "Beta/Gamma").forEach { File(r, it).mkdirs() }
        val s = kotlinx.coroutines.runBlocking { requireNotNull(c.sources.ensureLocalRoot(r.absolutePath, "PaneTest")) }
        src = s
        fun ref(p: String) = NodeRef(s.id, File(r, p).absolutePath)
        val alpha = ref("Alpha"); val beta = ref("Beta"); val gamma = ref("Beta/Gamma")

        wide()
        launch().use { sc ->
            val (left, right) = panes(sc)
            inst.runOnMainSync { left.open(alpha); right.open(beta) }
            waitUntil("both panes loaded") { left.state.value.crumbs.lastOrNull()?.first == alpha && right.state.value.crumbs.lastOrNull()?.first == beta }
            inst.runOnMainSync { left.open(gamma) }
            waitUntil("left at Gamma") { left.state.value.crumbs.lastOrNull()?.first == gamma }

            // Quick switch in the left pane (by its visible button) goes back to Alpha; the right pane does not move.
            var switchToAlpha = ""
            sc.onActivity { switchToAlpha = it.getString(R.string.switch_to, "Alpha") }
            compose.onNodeWithContentDescription(switchToAlpha).performClick()
            waitUntil("left back at Alpha") { left.state.value.location == alpha }
            assertEquals(beta, right.state.value.location)

            // Back belongs to the active (left) pane: it returns to Gamma, the folder it just left.
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUntil("left back to Gamma") { left.state.value.location == gamma }
            assertEquals(beta, right.state.value.location)

            // Rotation / window change keeps both panes where they were.
            sc.recreate()
            val (left2, right2) = panes(sc)
            assertEquals(gamma, left2.state.value.location)
            assertEquals(beta, right2.state.value.location)

            // The right pane's own Back walks only its own history.
            inst.runOnMainSync { assertEquals(true, right2.back()) }
            waitUntil("right back at places") { right2.state.value.location == null }
            assertEquals(gamma, left2.state.value.location)
        }
    }
}
