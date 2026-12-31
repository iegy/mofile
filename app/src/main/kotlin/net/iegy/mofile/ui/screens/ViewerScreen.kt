package net.iegy.mofile.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.media.Cue
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.data.EDIT_MAX_BYTES
import net.iegy.mofile.data.VaultControl
import net.iegy.mofile.storage.vault.Vault
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.KeepPrivate
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.activity
import net.iegy.mofile.ui.categoryIcon
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.InfoCard
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.category
import net.iegy.mofile.ui.deletePermanently
import net.iegy.mofile.ui.shareEntries
import net.iegy.mofile.ui.trashEntries
import net.iegy.mofile.ui.viewer.ImagePage
import net.iegy.mofile.ui.viewer.PdfDoc
import net.iegy.mofile.ui.viewer.PdfPage
import net.iegy.mofile.ui.viewer.PlayerCalls
import net.iegy.mofile.ui.viewer.PlayerPage
import net.iegy.mofile.ui.viewer.Properties
import net.iegy.mofile.ui.viewer.TextPage

private val PROSE_EXT = setOf("txt", "md", "srt", "vtt", "log", "csv")
private val TEXT_EXT = PROSE_EXT + setOf("json", "xml", "ini", "cfg", "conf", "yml", "yaml", "kt", "java", "py", "js", "html", "htm", "css", "sh", "properties", "gradle", "sql", "ass")

private fun isText(e: Entry): Boolean = e.mime?.startsWith("text/") == true || FileNames.extension(e.name) in TEXT_EXT
private fun isPdf(e: Entry): Boolean = e.mime == "application/pdf" || FileNames.extension(e.name) == "pdf"

/** Files that are looked through together: pictures with videos, and sounds with sounds. */
private fun album(e: Entry): Int? = when (e.category()) { Category.IMAGE, Category.VIDEO -> 0; Category.AUDIO -> 1; else -> null }

private suspend fun AppContainer.openWith(ctx: Context, e: Entry) {
    val apk = e.category() == Category.APK
    // Android lets an app start an install only when it declares that permission, and only the full edition does.
    if (apk && !access.fullFlavor) { ui.message.value = ctx.getString(R.string.apk_full_only); return }
    val uri = actions.contentUri(e)
    if (uri == null) { ui.message.value = ctx.getString(R.string.err_unavailable); return }
    val view = actions.openIntent(e, uri)
    runCatching { ctx.startActivity(if (apk) view else Intent.createChooser(view, ctx.getString(R.string.open_with))) }
        .onFailure { ui.message.value = ctx.getString(R.string.err_no_app) }
}

/** S04: shows pictures, videos, sounds, PDF and text inside MoFile; anything else offers the apps that can open it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen() {
    val c = LocalC.current
    val e = c.ui.viewer.collectAsState().value
    val list by c.ui.viewerList.collectAsState()
    if (e == null) {
        Scaffold(topBar = { MoTopBar("") }) { pad -> Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.FolderOpen, stringResource(R.string.err_not_found)) } }
        return
    }
    val secret = VaultControl.isVault(e.ref)
    KeepPrivate(secret)
    if (secret) {
        // Locking the vault closes what was open from it.
        val nav = LocalNav.current
        val state by c.vault.vault.state.collectAsState()
        LaunchedEffect(state) { if (state != Vault.State.OPEN) nav.popBackStack(Routes.VIEWER, inclusive = true) }
        if (state != Vault.State.OPEN) return
    }
    var info by rememberSaveable { mutableStateOf(c.ui.viewerInfo.value && album(e) != null) }
    val quiet = rememberSaveable { c.ui.viewerInfo.value }
    LaunchedEffect(Unit) { c.ui.viewerInfo.value = false }
    val group = album(e)
    if (group != null) {
        val items = remember(list, group) { list.filter { !it.isDirectory && album(it) == group }.takeIf { l -> l.any { it.ref == e.ref } } ?: listOf(e) }
        Gallery(items, e, autoplay = !quiet, onInfo = { info = true })
    } else Document(e, onInfo = { info = true })
    if (info) ModalBottomSheet({ info = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) { Properties(e) }
    }
}

@Composable
private fun MoreMenu(e: Entry, tint: Color, onInfo: () -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more), tint = tint) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(stringResource(R.string.open_with)) }, { open = false; scope.launch { c.openWith(ctx, e) } })
            DropdownMenuItem({ Text(stringResource(R.string.properties)) }, { open = false; onInfo() })
        }
    }
}

@Composable
private fun Gallery(items: List<Entry>, start: Entry, autoplay: Boolean, onInfo: () -> Unit) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(items.indexOfFirst { it.ref == start.ref }.coerceAtLeast(0)) { items.size }
    var bars by rememberSaveable { mutableStateOf(true) }
    var lost by remember { mutableStateOf<Entry?>(null) }
    // The file that was tapped plays by itself. A video reached by swiping waits for its play button; the next song does not.
    val opened = remember { start.ref.key() }
    val now = items[pager.settledPage.coerceIn(0, items.lastIndex)]
    LaunchedEffect(now) { c.ui.viewer.value = now }

    val window = remember(view) { view.context.activity()?.window }
    val insets = remember(window) { window?.let { WindowCompat.getInsetsController(it, view) } }
    DisposableEffect(insets) {
        val light = Pair(insets?.isAppearanceLightStatusBars == true, insets?.isAppearanceLightNavigationBars == true)
        insets?.isAppearanceLightStatusBars = false
        insets?.isAppearanceLightNavigationBars = false
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            insets?.show(WindowInsetsCompat.Type.systemBars())
            insets?.isAppearanceLightStatusBars = light.first
            insets?.isAppearanceLightNavigationBars = light.second
            window?.context?.activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    LaunchedEffect(bars, insets) { if (bars) insets?.show(WindowInsetsCompat.Type.systemBars()) else insets?.hide(WindowInsetsCompat.Type.systemBars()) }
    val audio = now.category() == Category.AUDIO
    LaunchedEffect(audio) { if (audio) bars = true }

    fun leave(e: Entry) {
        val rest = items - e
        if (rest.isEmpty()) { nav.popBackStack(); return }
        // The neighbour becomes the open file first: the viewer only keeps a list that holds the open file.
        if (c.ui.viewer.value?.ref == e.ref) c.ui.viewer.value = rest[items.indexOf(e).coerceIn(0, rest.lastIndex)]
        c.ui.viewerList.value = rest
    }
    fun rotate() {
        val a = window?.context?.activity() ?: return
        a.requestedOrientation = if (a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize().testTag("viewer_pager"), key = { items[it].ref.key() }, pageSpacing = 16.dp) { i ->
            val e = items[i]
            val active = pager.settledPage == i
            var model by remember(e) { mutableStateOf<Any?>(null) }
            var failed by remember(e) { mutableStateOf(false) }
            var cues by remember(e) { mutableStateOf<List<Cue>>(emptyList()) }
            var wanted by remember(e) { mutableStateOf(e.category() == Category.AUDIO || autoplay && e.ref.key() == opened) }
            val video = e.category() == Category.VIDEO
            LaunchedEffect(e) { model = c.actions.imageModel(e) }
            LaunchedEffect(e, active) { if (active && video && cues.isEmpty()) cues = c.actions.subtitles(e) }
            val m = model
            when {
                failed -> CantShow(e, Color.White, R.string.viewer_cant_show) { scope.launch { c.openWith(ctx, e) } }
                m == null -> {}
                e.category() == Category.IMAGE -> ImagePage(m, e.name, active, { bars = !bars }, { failed = true })
                active && wanted -> PlayerPage(
                    e.ref.key(), m, e.name, video, autoplay || e.ref.key() != opened, bars, cues, c.ui.resume,
                    PlayerCalls(
                        toggleBars = { bars = !bars }, hideBars = { bars = false }, rotate = ::rotate,
                        skip = { by -> (i + by).takeIf { it in items.indices }?.let { to -> { scope.launch { pager.animateScrollToPage(to) } } } },
                        failed = { failed = true },
                    ),
                )
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (video) {
                        AsyncImage(m, e.name, Modifier.fillMaxSize())
                        IconButton({ wanted = true }, Modifier.size(88.dp).testTag("viewer_play")) { Icon(Icons.Filled.PlayCircle, stringResource(R.string.player_play), Modifier.size(80.dp), tint = Color.White) }
                    } else Icon(categoryIcon(Category.AUDIO), null, Modifier.size(96.dp), tint = Color.White.copy(alpha = 0.6f))
                }
            }
        }
        if (bars || audio) Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(now.name, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                if (items.size > 1) Text("${pager.settledPage.coerceAtMost(items.lastIndex) + 1} / ${items.size}", Modifier.testTag("viewer_count"), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
            }
            IconButton({ scope.launch { c.shareEntries(ctx, listOf(now)) } }) { Icon(Icons.Filled.Share, stringResource(R.string.share), tint = Color.White) }
            IconButton({
                val e = now
                if (VaultControl.isVault(e.ref)) lost = e // no trash in there: it is asked first
                else c.scope.launch {
                    val kept = c.trashEntries(ctx, listOf(e))
                    if (kept.isNotEmpty()) lost = e else if (c.actions.stat(e.ref) !is StorageResult.Ok) scope.launch { leave(e) }
                }
            }, Modifier.testTag("viewer_trash")) { Icon(Icons.Filled.Delete, stringResource(R.string.to_trash), tint = Color.White) }
            MoreMenu(now, Color.White, onInfo)
        }
    }
    lost?.let { e ->
        ConfirmDialog(
            title = pluralStringResource(if (VaultControl.isVault(e.ref)) R.plurals.delete_permanent_title else R.plurals.not_recoverable_title, 1, 1),
            body = stringResource(if (VaultControl.isVault(e.ref)) R.string.delete_permanent_body else R.string.not_recoverable_body),
            confirm = stringResource(R.string.delete_permanently), danger = true, onDismiss = { lost = null },
        ) {
            lost = null
            if (VaultControl.isVault(e.ref)) c.scope.launch { if (c.vault.vault.delete(listOf(e.ref.id)) > 0) scope.launch { leave(e) } }
            else c.scope.launch { c.deletePermanently(ctx, listOf(e)); if (c.actions.stat(e.ref) !is StorageResult.Ok) scope.launch { leave(e) } }
        }
    }
}

@Composable
private fun Document(e: Entry, onInfo: () -> Unit) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(e) { mutableStateOf(isPdf(e) || isText(e)) }
    var pdf by remember(e) { mutableStateOf<PdfDoc?>(null) }
    var text by remember(e) { mutableStateOf<Pair<String, Boolean>?>(null) }
    // Entries from search or recent files carry no permissions, so ask the storage before offering Edit.
    var editable by remember(e) { mutableStateOf<Entry?>(null) }
    var night by rememberSaveable { mutableStateOf(false) }
    var wrap by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(e) {
        if (isPdf(e)) pdf = c.actions.imageModel(e)?.let { PdfDoc.open(ctx, it) }
        else if (isText(e)) {
            text = c.actions.textPreview(e.ref)
            val fresh = (c.actions.stat(e.ref) as? StorageResult.Ok)?.value
            editable = fresh?.takeIf { it.caps.canWrite && (it.size ?: 0L) <= EDIT_MAX_BYTES && text != null }
        }
        busy = false
    }
    val actions: @Composable RowScope.() -> Unit = {
        editable?.let { f -> IconButton({ c.ui.editor.value = f; nav.navigate(Routes.EDITOR) }, Modifier.testTag("viewer_edit")) { Icon(Icons.Filled.Edit, stringResource(R.string.edit)) } }
        if (pdf != null) IconButton({ night = !night }) { Icon(if (night) Icons.Filled.LightMode else Icons.Filled.DarkMode, stringResource(R.string.pdf_night)) }
        if (text != null) IconButton({ wrap = !wrap }) { Icon(Icons.AutoMirrored.Filled.WrapText, stringResource(R.string.text_wrap)) }
        if (!e.isDirectory) {
            IconButton({ scope.launch { c.shareEntries(ctx, listOf(e)) } }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
            MoreMenu(e, MaterialTheme.colorScheme.onSurfaceVariant, onInfo)
        }
    }
    Scaffold(topBar = { MoTopBar(e.name, actions = actions) }) { pad ->
        Box(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
            when {
                busy -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                pdf != null -> PdfPage(pdf!!, night, c.scope)
                text != null -> TextPage(text!!.first, text!!.second, FileNames.extension(e.name) !in PROSE_EXT, wrap)
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                    val note = when {
                        e.isDirectory -> null
                        e.category() == Category.APK -> R.string.apk_note
                        isPdf(e) -> R.string.pdf_cant_open
                        isText(e) -> R.string.viewer_cant_read
                        else -> R.string.viewer_no_preview
                    }
                    CantShow(e, MaterialTheme.colorScheme.onSurface, note, fill = false) { scope.launch { c.openWith(ctx, e) } }
                    InfoCard { Properties(e) }
                }
            }
        }
    }
}

@Composable
private fun CantShow(e: Entry, color: Color, note: Int?, fill: Boolean = true, open: () -> Unit) {
    val cat = e.category()
    Column(
        (if (fill) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(categoryIcon(cat), null, Modifier.size(72.dp), tint = if (fill) color else MaterialTheme.colorScheme.primary)
        if (note != null) {
            Text(stringResource(note), color = color, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Button(open) { Text(stringResource(if (cat == Category.APK) R.string.apk_install else R.string.open_with)) }
        }
    }
}
