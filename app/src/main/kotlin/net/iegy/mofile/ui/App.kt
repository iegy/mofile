package net.iegy.mofile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.ui.screens.AboutScreen
import net.iegy.mofile.ui.screens.AccessScreen
import net.iegy.mofile.ui.screens.BasketScreen
import net.iegy.mofile.ui.screens.BrowseScreen
import net.iegy.mofile.ui.screens.BrowserVm
import net.iegy.mofile.ui.screens.DestinationScreen
import net.iegy.mofile.ui.screens.EditorScreen
import net.iegy.mofile.ui.screens.FavoritesScreen
import net.iegy.mofile.ui.screens.LargeFilesScreen
import net.iegy.mofile.ui.screens.HomeScreen
import net.iegy.mofile.ui.screens.LicensesScreen
import net.iegy.mofile.ui.screens.OpsScreen
import net.iegy.mofile.ui.screens.RenameScreen
import net.iegy.mofile.ui.screens.SearchScreen
import net.iegy.mofile.ui.screens.SettingsScreen
import net.iegy.mofile.ui.screens.SourcesScreen
import net.iegy.mofile.ui.screens.SpaceScreen
import net.iegy.mofile.ui.screens.TabsVm
import net.iegy.mofile.ui.screens.TrashScreen
import net.iegy.mofile.ui.screens.VaultBar
import net.iegy.mofile.ui.screens.VaultScreen
import net.iegy.mofile.ui.screens.ViewerScreen
import net.iegy.mofile.ui.screens.ZipBrowseScreen

val LocalC = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
val LocalNav = staticCompositionLocalOf<NavHostController> { error("NavController not provided") }

object Routes {
    const val ACCESS = "access"
    const val HOME = "home"
    const val BROWSE = "browse"
    const val SPACE = "space"
    const val SEARCH = "search"
    const val OPS = "ops"
    const val BASKET = "basket"
    const val TRASH = "trash"
    const val SETTINGS = "settings"
    const val SOURCES = "sources"
    const val ABOUT = "about"
    const val LICENSES = "licenses"
    const val VIEWER = "viewer"
    const val DEST = "dest"
    const val RENAME = "rename"
    const val ZIP = "zip"
    const val LARGE = "large"
    const val FAVORITES = "favorites"
    const val EDITOR = "editor"
    const val VAULT = "vault"
    val TOP = listOf(HOME, BROWSE, SPACE)
    /** Screens that may be opened directly from the launch intent (notification, shortcuts, screenshot tests). None acts on files by itself. */
    val ENTRY = setOf(BROWSE, OPS, BASKET, TRASH, SETTINGS, SOURCES, ABOUT, LICENSES, SPACE, SEARCH, LARGE, FAVORITES, VAULT)
}

/** Switches to a bottom-bar tab, keeping each tab's own back stack and scroll. */
fun NavHostController.tab(route: String) = navigate(route) {
    popUpTo(Routes.HOME) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

/** Opens [ref] in the browser tab (used by search results, operations "open destination", home shortcuts). */
fun AppContainer.openInBrowser(nav: NavHostController, ref: net.iegy.mofile.core.model.NodeRef, highlightKey: String? = null, fromSearch: Boolean = false) {
    ui.highlight.value = highlightKey
    ui.openLocation.value = ref
    if (fromSearch) {
        ui.returnToSearch.value = true
        nav.navigate(Routes.BROWSE)
    } else {
        ui.returnToSearch.value = false
        nav.tab(Routes.BROWSE)
    }
}

@Composable
fun MoFileRoot(c: AppContainer, startRoute: String?, onStartRouteConsumed: () -> Unit) {
    val nav = rememberNavController()
    val tabs: TabsVm = viewModel(key = "tabs")
    val pane1: BrowserVm = viewModel(key = "pane1")
    val snack = remember { SnackbarHostState() }
    val selecting by c.ui.selecting.collectAsState()
    val archiveJob by c.archives.current.collectAsState()
    val vaultJob by c.vault.job.collectAsState()
    val copying by remember { c.engine.progress.map { it.isNotEmpty() }.distinctUntilChanged() }.collectAsState(false)
    val basket by c.basket.items.collectAsState(initial = emptyList())
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val start = remember { if (c.settings.current.accessChoiceMade) Routes.HOME else Routes.ACCESS }

    // Consume once before suspending. Clearing the event must neither cancel the snackbar
    // nor replay an old message in the next Activity.
    LaunchedEffect(c) {
        c.ui.message.filterNotNull().collect { message ->
            if (c.ui.message.compareAndSet(message, null)) snack.showSnackbar(message)
        }
    }
    LaunchedEffect(c) {
        c.ui.undo.filterNotNull().collect { undo ->
            if (!c.ui.undo.compareAndSet(undo, null)) return@collect
            val result = snack.showSnackbar(undo.message, undo.actionLabel, withDismissAction = true,
                duration = androidx.compose.material3.SnackbarDuration.Long)
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) c.scope.launch { undo.action() }
        }
    }
    // Wait for the first back stack entry: before it exists the NavHost has no graph and navigate() throws.
    val graphReady = entry != null
    LaunchedEffect(startRoute, graphReady) {
        if (startRoute == null || !graphReady) return@LaunchedEffect
        if (startRoute in Routes.ENTRY && c.settings.current.accessChoiceMade) {
            nav.navigate(startRoute) { launchSingleTop = true }
        }
        onStartRouteConsumed()
    }

    CompositionLocalProvider(LocalC provides c, LocalNav provides nav) {
        val top = route in Routes.TOP
        // Nested screens own their action bars. The outer scaffold cannot measure them.
        val hasActions = selecting || route == Routes.LARGE || route == Routes.ZIP || route == Routes.BASKET ||
            route == Routes.RENAME || route == Routes.DEST || route == Routes.VAULT
        // A message must never cover the Paste button.
        val pasting = c.ui.clip.collectAsState().value != null && route == Routes.BROWSE
        Scaffold(
            snackbarHost = { SnackbarHost(snack, Modifier.padding(bottom = if (hasActions) 88.dp else if (pasting) 64.dp else 0.dp)) },
            bottomBar = {
                Column {
                ArchiveBar()
                VaultBar()
                if (route != Routes.OPS) OpsBar { nav.navigate(Routes.OPS) { launchSingleTop = true } }
                if (top && !selecting) Column {
                    AnimatedVisibility(basket.isNotEmpty()) { BasketBar(basket.size) { nav.navigate(Routes.BASKET) } }
                    NavigationBar {
                        NavItem(Icons.Filled.Home, R.string.nav_home, route == Routes.HOME) { nav.tab(Routes.HOME) }
                        NavItem(Icons.Filled.Folder, R.string.nav_browse, route == Routes.BROWSE) { nav.tab(Routes.BROWSE) }
                        NavItem(Icons.Filled.PieChart, R.string.nav_space, route == Routes.SPACE) { nav.tab(Routes.SPACE) }
                    }
                }
                }
            },
        ) { pad ->
            NavHost(
                nav, startDestination = start,
                modifier = Modifier.padding(bottom = if ((top && !selecting) || archiveJob != null || vaultJob != null || copying) pad.calculateBottomPadding() else 0.dp),
                // Soft fade with a slight zoom: works the same in Arabic and English, and never slides content sideways.
                enterTransition = { fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.96f) },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 1.03f) },
                popExitTransition = { fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.96f) },
            ) {
                composable(Routes.ACCESS) { AccessScreen() }
                composable(Routes.HOME) { HomeScreen() }
                composable(Routes.BROWSE) {
                    // Current window width, so split screen and resizing switch layouts too. Pane state lives in the view models.
                    val wide = LocalConfiguration.current.screenWidthDp >= 840
                    val twoPanePref = c.settings.prefs.collectAsState().value.twoPane
                    BrowseScreen(tabs, pane1, wide = wide, twoPane = wide && twoPanePref)
                }
                composable(Routes.SPACE) { SpaceScreen() }
                composable(Routes.SEARCH) { SearchScreen() }
                composable(Routes.OPS) { OpsScreen() }
                composable(Routes.BASKET) { BasketScreen() }
                composable(Routes.TRASH) { TrashScreen() }
                composable(Routes.SETTINGS) { SettingsScreen() }
                composable(Routes.SOURCES) { SourcesScreen() }
                composable(Routes.ABOUT) { AboutScreen() }
                composable(Routes.LICENSES) { LicensesScreen() }
                composable(Routes.VIEWER) { ViewerScreen() }
                composable(Routes.DEST) { DestinationScreen() }
                composable(Routes.RENAME) { RenameScreen() }
                composable(Routes.ZIP) { ZipBrowseScreen() }
                composable(Routes.LARGE) { LargeFilesScreen() }
                composable(Routes.FAVORITES) { FavoritesScreen() }
                composable(Routes.EDITOR) { EditorScreen() }
                composable(Routes.VAULT) { VaultScreen() }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(icon: ImageVector, label: Int, selected: Boolean, onClick: () -> Unit) {
    NavigationBarItem(selected = selected, onClick = onClick, icon = { Icon(icon, null) }, label = { Text(stringResource(label)) })
}

@Composable
private fun BasketBar(count: Int, onOpen: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onOpen).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.ShoppingBasket, null)
            Spacer(Modifier.width(12.dp))
            Text(pluralStringResource(R.plurals.basket_bar, count, count), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.open))
        }
    }
}

/** Progress of a ZIP being made or extracted, on every screen, with a cancel button. */
@Composable
private fun ArchiveBar() {
    val c = LocalC.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val job by c.archives.current.collectAsState()
    val j = job ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val title = if (j.kind == net.iegy.mofile.data.ArchiveJobs.Kind.CREATE) R.string.archive_creating else R.string.archive_extracting_name
                    Text(stringResource(title, j.name), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                    val done = Fmt.size(ctx, j.doneBytes)
                    Text(if (j.totalBytes != null && j.totalBytes > 0) stringResource(R.string.archive_progress, done, Fmt.size(ctx, j.totalBytes)) else done,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.TextButton({ c.archives.cancel() }, Modifier.semantics { contentDescription = ctx.getString(R.string.archive_cancel_desc) }) { Text(stringResource(R.string.cancel)) }
            }
            val total = j.totalBytes
            if (total != null && total > 0) androidx.compose.material3.LinearProgressIndicator(progress = { (j.doneBytes.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
