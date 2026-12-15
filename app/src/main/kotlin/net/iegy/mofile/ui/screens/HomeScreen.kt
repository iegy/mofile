package net.iegy.mofile.ui.screens

import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.util.DayGroups
import net.iegy.mofile.data.CategoryStat
import net.iegy.mofile.data.HomeShortcut
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.categoryColor
import net.iegy.mofile.ui.categoryIcon
import net.iegy.mofile.ui.categoryLabel
import net.iegy.mofile.ui.components.OpsAction
import net.iegy.mofile.ui.components.category
import net.iegy.mofile.ui.isDarkUi
import net.iegy.mofile.ui.openEntry
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.rememberFolderPicker
import net.iegy.mofile.ui.theme.MoColors

data class Capacity(val total: Long?, val free: Long?)

/** Capacity only when the system reports it; SAF trees usually report free space only. */
suspend fun capacityOf(c: AppContainer, s: Source): Capacity = withContext(Dispatchers.IO) {
    if (s.accessState != AccessState.GRANTED) return@withContext Capacity(null, null)
    if (s.kind == SourceKind.LOCAL_FS) runCatching { StatFs(s.grant).let { Capacity(it.totalBytes, it.availableBytes) } }.getOrDefault(Capacity(null, null))
    else Capacity(null, runCatching { c.sources.backend(s).freeSpace(s.rootRef) }.getOrNull())
}

private val HOME_CATEGORIES = listOf(Category.IMAGE, Category.VIDEO, Category.AUDIO, Category.DOCUMENT, Category.ARCHIVE, Category.APK)

/** Search words the query parser already understands for each kind. */
private fun searchWord(c: Category) = when (c) {
    Category.IMAGE -> "images"
    Category.VIDEO -> "videos"
    Category.AUDIO -> "audio"
    Category.DOCUMENT -> "documents"
    Category.ARCHIVE -> "archives"
    Category.APK -> "apk"
    else -> ""
}

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun HomeScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val prefs by c.settings.prefs.collectAsState()
    val idx by c.indexer.state.collectAsState()
    val pick = rememberFolderPicker()
    val granted = remember(sources) { sources.filter { it.accessState == AccessState.GRANTED } }
    val volumes = remember(granted) { Identity.coverage(granted) }
    val grantedIds = volumes.map { it.id }
    val cards = volumes.ifEmpty { sources }
    val byId = remember(sources) { sources.associateBy { it.id } }
    val recent by remember(grantedIds) { c.db.index().observeRecent(grantedIds, 24) }.collectAsState(initial = emptyList())
    var caps by remember { mutableStateOf<Map<String, Capacity>>(emptyMap()) }
    var stats by remember(grantedIds) { mutableStateOf<Map<Category, CategoryStat>?>(null) }
    var editShortcuts by remember { mutableStateOf(false) }
    val scanning = grantedIds.any { idx[it]?.running == true }
    val partial = grantedIds.any { idx[it]?.complete == false }

    LaunchedEffect(sources, grantedIds.map { idx[it]?.finishedAt }) { caps = sources.associate { it.id to capacityOf(c, it) } }
    // Fresh numbers once per app start, on the index's own low-priority thread.
    LaunchedEffect(grantedIds) { delay(400); grantedIds.forEach { c.indexer.scanOncePerLaunch(it) } }
    // Recount after the index settles (it changes in batches while a scan runs).
    LaunchedEffect(grantedIds) {
        c.db.index().observeCount().debounce(1200).collect { stats = c.home.categoryStats(grantedIds) }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.mofile_logo), null, Modifier.size(34.dp), tint = Color.Unspecified)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.home_tagline), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            actions = {
                OpsAction()
                IconButton({ nav.navigate(Routes.SETTINGS) }) { Icon(Icons.Filled.Settings, stringResource(R.string.settings_title)) }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "search") { SearchPill { c.ui.searchText.value = ""; nav.navigate(Routes.SEARCH) } }

            // Storage: one card per place, with the "Analyze" button.
            item(key = "storage") {
                if (cards.isEmpty()) AddPlaceCard(pick)
                else if (cards.size == 1) StorageCard(cards[0], caps[cards[0].id], Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(), c, nav)
                else LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(cards, key = { it.id }) { s -> StorageCard(s, caps[s.id], Modifier.width(300.dp), c, nav) }
                }
            }

            // Categories with their size and count.
            if (granted.isNotEmpty()) {
                item(key = "cat-title") { SectionHeader(stringResource(R.string.home_categories)) }
                item(key = "cat-grid") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (partial && !scanning) Text(stringResource(R.string.space_partial), style = MaterialTheme.typography.bodySmall)
                        AnimatedVisibility(scanning) {
                            Column {
                                Text(stringResource(R.string.home_indexing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
                            }
                        }
                        HOME_CATEGORIES.chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                row.forEach { cat ->
                                    CategoryTile(cat, stats?.get(cat), Modifier.weight(1f)) {
                                        c.ui.searchText.value = searchWord(cat); nav.navigate(Routes.SEARCH)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Shortcuts the person picks.
            item(key = "sc-title") {
                SectionHeader(stringResource(R.string.home_shortcuts)) {
                    TextButton({ editShortcuts = true }) {
                        Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.edit))
                    }
                }
            }
            item(key = "sc-row") {
                if (prefs.shortcuts.isEmpty()) {
                    Text(stringResource(R.string.home_shortcuts_none), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(prefs.shortcuts, key = { it.name }) { sc ->
                        ShortcutTile(sc, prefs.showHidden, Modifier.animateItem()) { openShortcut(c, nav, sc, granted) }
                    }
                }
            }

            // Recent files, grouped by day.
            if (prefs.showRecent && recent.isNotEmpty() && recent.all { it.sourceId in grantedIds }) {
                item(key = "recent-title") { SectionHeader(stringResource(R.string.home_recent)) }
                DayGroups.byDay(recent) { it.modified }.forEach { (day, rows) ->
                    item(key = "day-$day") {
                        Column(Modifier.animateItem()) {
                            Text(dayLabel(day), Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(rows, key = { it.refKey }) { r ->
                                    val e = r.toEntry() ?: return@items
                                    RecentCard(e, c.actions.imageModelSync(byId[e.ref.sourceId], e), Modifier.animateItem()) {
                                        c.openEntry(nav, e) { d -> c.openInBrowser(nav, d.ref) }
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }

            // Keep additional grants accessible without listing the storage cards twice.
            if (sources.isNotEmpty()) {
                val additional = sources.filterNot { it in cards }
                item(key = "places-title") {
                    if (additional.isNotEmpty()) SectionHeader(stringResource(R.string.home_places))
                    TextButton(pick, Modifier.padding(horizontal = 16.dp)) {
                        Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.add_folder))
                    }
                }
                items(additional, key = { "place-" + it.id }) { s ->
                    PlaceRow(s, caps[s.id], Modifier.animateItem()) {
                        if (s.accessState == AccessState.GRANTED) c.openInBrowser(nav, s.rootRef) else nav.navigate(Routes.SOURCES)
                    }
                }
            }
        }
    }

    if (editShortcuts) ShortcutEditor(prefs.shortcuts, onDismiss = { editShortcuts = false }) { chosen ->
        c.settings.update { it.copy(shortcuts = chosen) }; editShortcuts = false
    }
}

private fun openShortcut(c: AppContainer, nav: NavHostController, sc: HomeShortcut, granted: List<Source>) {
    when (sc) {
        HomeShortcut.FAVORITES -> nav.navigate(Routes.FAVORITES)
        HomeShortcut.LARGE_FILES -> nav.navigate(Routes.LARGE)
        HomeShortcut.TRASH -> nav.navigate(Routes.TRASH)
        HomeShortcut.BASKET -> nav.navigate(Routes.BASKET)
        HomeShortcut.OPERATIONS -> nav.navigate(Routes.OPS)
        HomeShortcut.SPACE -> nav.navigate(Routes.SPACE)
        HomeShortcut.HIDDEN_FILES -> {
            val now = !c.settings.current.showHidden
            c.settings.update { it.copy(showHidden = now) }
            c.ui.message.value = c.app.getString(if (now) R.string.hidden_now_shown else R.string.hidden_now_hidden)
        }
        HomeShortcut.DOWNLOADS -> {
            // Full access: the real Download folder. Otherwise a search for downloads inside the chosen folders.
            val local = granted.firstOrNull { it.kind == SourceKind.LOCAL_FS && java.io.File(it.grant, Environment.DIRECTORY_DOWNLOADS).isDirectory }
            if (local != null) c.openInBrowser(nav, NodeRef(local.id, java.io.File(local.grant, Environment.DIRECTORY_DOWNLOADS).absolutePath))
            else { c.ui.searchText.value = "downloads"; nav.navigate(Routes.SEARCH) }
        }
    }
}

@Composable
private fun dayLabel(day: Long?): String {
    if (day == null) return stringResource(R.string.date_unknown)
    return when (DayGroups.daysAgo(day, System.currentTimeMillis())) {
        0 -> stringResource(R.string.today)
        1 -> stringResource(R.string.yesterday)
        else -> {
            val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.getDefault()
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale).format(java.util.Date(day))
        }
    }
}

@Composable
fun SectionHeader(text: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 6.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        action?.invoke()
    }
}

@Composable
private fun SearchPill(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).heightIn(min = 52.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Navy-to-turquoise card (the logo's colours) with an animated usage ring and the "Analyze" button. */
@Composable
private fun StorageCard(s: Source, cap: Capacity?, modifier: Modifier, c: AppContainer, nav: NavHostController) {
    val ctx = LocalContext.current
    val ok = s.accessState == AccessState.GRANTED
    val total = cap?.total
    val free = cap?.free
    val fraction = if (total != null && free != null && total > 0) ((total - free).toDouble() / total).toFloat().coerceIn(0f, 1f) else null
    val anim = remember(s.id) { Animatable(0f) }
    LaunchedEffect(fraction) { if (fraction != null) anim.animateTo(fraction, tween(900, easing = FastOutSlowInEasing)) }
    val brush = Brush.linearGradient(
        if (isDarkUi()) listOf(Color(0xFF12324F), Color(0xFF0B5C55)) else listOf(MoColors.Navy, Color(0xFF14786C)),
        start = Offset.Zero, end = Offset(900f, 600f),
    )
    Surface(
        onClick = { if (ok) c.openInBrowser(nav, s.rootRef) else nav.navigate(Routes.SOURCES) },
        modifier = modifier.animateContentSize(),
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
    ) {
        Box(Modifier.background(brush).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (ok) Icons.Outlined.SdStorage else Icons.Filled.Warning, null, Modifier.size(20.dp), tint = Color.White.copy(alpha = 0.9f))
                        Spacer(Modifier.width(8.dp))
                        Text(s.label, style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(10.dp))
                    when {
                        !ok -> Text(stringResource(R.string.place_needs_relink), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        total != null && free != null -> {
                            Text(stringResource(R.string.storage_used_fmt, Fmt.size(ctx, total - free), Fmt.size(ctx, total)), color = Color.White, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.free_fmt, Fmt.size(ctx, free)), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                        }
                        free != null -> Text(stringResource(R.string.free_fmt, Fmt.size(ctx, free)), color = Color.White, style = MaterialTheme.typography.bodyLarge)
                        else -> Text(stringResource(if (s.kind == SourceKind.SAF_TREE) R.string.place_folder else R.string.place_storage), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(14.dp))
                    if (ok) FilledTonalButton(
                        { nav.navigate(Routes.SPACE) },
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = 0.18f), contentColor = Color.White),
                    ) {
                        Icon(Icons.Filled.PieChart, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.analyze))
                    }
                }
                if (fraction != null) {
                    Spacer(Modifier.width(12.dp))
                    UsageRing(anim.value, Modifier.size(96.dp))
                }
            }
        }
    }
}

@Composable
private fun UsageRing(f: Float, modifier: Modifier) {
    val warn = f > 0.9f
    val pct = (f * 100).toInt()
    Box(modifier.semantics { contentDescription = "$pct%" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 10.dp.toPx()
            val tl = Offset(w / 2, w / 2)
            val arc = Size(size.width - w, size.height - w)
            drawArc(Color.White.copy(alpha = 0.2f), 0f, 360f, false, tl, arc, style = Stroke(w))
            drawArc(if (warn) Color(0xFFFFB4AB) else Color(0xFF7FF0DF), -90f, 360f * f, false, tl, arc, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text("$pct%", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AddPlaceCard(pick: () -> Unit) {
    Surface(
        onClick = pick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.onPrimary)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(stringResource(R.string.home_no_places), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(stringResource(R.string.home_no_places_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

@Composable
private fun CategoryTile(cat: Category, stat: CategoryStat?, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val tint = categoryColor(cat)
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 112.dp), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(categoryIcon(cat), null, tint = tint)
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(categoryLabel(cat)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AnimatedContent(stat, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(150)) }, label = "stat") { st ->
                Column {
                    if (st == null) Text("…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else {
                        Text(Fmt.size(ctx, st.bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        Text(pluralStringResource(R.plurals.home_files_n, st.count, Fmt.number(ctx, st.count)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

fun shortcutIcon(sc: HomeShortcut, hiddenShown: Boolean): ImageVector = when (sc) {
    HomeShortcut.FAVORITES -> Icons.Filled.Star
    HomeShortcut.LARGE_FILES -> Icons.Outlined.Straighten
    HomeShortcut.DOWNLOADS -> Icons.Filled.Download
    HomeShortcut.HIDDEN_FILES -> if (hiddenShown) Icons.Filled.Visibility else Icons.Filled.VisibilityOff
    HomeShortcut.TRASH -> Icons.Filled.Delete
    HomeShortcut.BASKET -> Icons.Filled.ShoppingBasket
    HomeShortcut.OPERATIONS -> Icons.Filled.SwapVert
    HomeShortcut.SPACE -> Icons.Filled.PieChart
}

fun shortcutLabel(sc: HomeShortcut): Int = when (sc) {
    HomeShortcut.FAVORITES -> R.string.sc_favorites
    HomeShortcut.LARGE_FILES -> R.string.sc_large
    HomeShortcut.DOWNLOADS -> R.string.cat_downloads
    HomeShortcut.HIDDEN_FILES -> R.string.sc_hidden
    HomeShortcut.TRASH -> R.string.trash_title
    HomeShortcut.BASKET -> R.string.basket_title
    HomeShortcut.OPERATIONS -> R.string.ops_title
    HomeShortcut.SPACE -> R.string.sc_space
}

@Composable
private fun ShortcutTile(sc: HomeShortcut, hiddenShown: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(onClick = onClick, modifier = modifier.width(92.dp).heightIn(min = 100.dp), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 12.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                AnimatedContent(shortcutIcon(sc, hiddenShown), label = "sc") { Icon(it, null, tint = accent) }
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(shortcutLabel(sc)), style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            if (sc == HomeShortcut.HIDDEN_FILES) Text(
                stringResource(if (hiddenShown) R.string.hidden_state_shown else R.string.hidden_state_hidden),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

@Composable
private fun RecentCard(e: Entry, model: Any?, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val cat = e.category()
    val tint = categoryColor(cat)
    Column(modifier.width(108.dp).clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        Box(Modifier.size(108.dp).clip(RoundedCornerShape(18.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(categoryIcon(cat), null, Modifier.size(36.dp), tint = tint)
            if (model != null && (cat == Category.IMAGE || cat == Category.VIDEO)) {
                AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(e.name, Modifier.padding(horizontal = 2.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(Fmt.size(ctx, e.size), Modifier.padding(horizontal = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun PlaceRow(s: Source, cap: Capacity?, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val ok = s.accessState == AccessState.GRANTED
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                Icon(
                    if (!ok) Icons.Filled.Warning else if (s.kind == SourceKind.SAF_TREE) Icons.Outlined.FolderOpen else Icons.Outlined.SdStorage, null,
                    tint = if (ok) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = when {
                    !ok -> stringResource(R.string.place_needs_relink)
                    cap?.free != null -> stringResource(R.string.free_fmt, Fmt.size(ctx, cap!!.free))
                    else -> stringResource(if (s.kind == SourceKind.SAF_TREE) R.string.place_folder else R.string.place_storage)
                }
                Text(sub, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Pick which shortcuts show and their order (tick to show, arrows to move). */
@Composable
private fun ShortcutEditor(current: List<HomeShortcut>, onDismiss: () -> Unit, onSave: (List<HomeShortcut>) -> Unit) {
    val order = remember { mutableStateListOf<HomeShortcut>().apply { addAll(current); addAll(HomeShortcut.entries.filter { it !in current }) } }
    val on = remember { mutableStateListOf<HomeShortcut>().apply { addAll(current) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_shortcuts_edit)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(order.toList(), key = { it.name }) { sc ->
                    val i = order.indexOf(sc)
                    Row(Modifier.fillMaxWidth().animateItem().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sc in on, { v -> if (v) on.add(sc) else on.remove(sc) })
                        Icon(shortcutIcon(sc, false), null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(shortcutLabel(sc)), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        IconButton({ order.removeAt(i); order.add(i - 1, sc) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.move_up)) }
                        IconButton({ order.removeAt(i); order.add(i + 1, sc) }, enabled = i < order.size - 1) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.move_down)) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onSave(order.filter { it in on }) }) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                TextButton({
                    order.clear(); order.addAll(HomeShortcut.DEFAULT); order.addAll(HomeShortcut.entries.filter { it !in HomeShortcut.DEFAULT })
                    on.clear(); on.addAll(HomeShortcut.DEFAULT)
                }) { Text(stringResource(R.string.reset)) }
                TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
