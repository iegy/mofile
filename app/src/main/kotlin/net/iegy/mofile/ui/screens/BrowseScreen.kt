package net.iegy.mofile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.data.Density
import net.iegy.mofile.data.SortBy
import net.iegy.mofile.ui.Clip
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.DestRequest
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.addToBasket
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.FileCell
import net.iegy.mofile.ui.components.FileRow
import net.iegy.mofile.ui.components.NameDialog
import net.iegy.mofile.ui.components.OpsAction
import net.iegy.mofile.ui.deletePermanently
import net.iegy.mofile.ui.errorText
import net.iegy.mofile.ui.foldersChanged
import net.iegy.mofile.ui.nameError
import net.iegy.mofile.ui.openEntry
import net.iegy.mofile.ui.PasteBar
import net.iegy.mofile.ui.paste
import net.iegy.mofile.ui.pinFolder
import net.iegy.mofile.ui.rememberFolderPicker
import net.iegy.mofile.ui.renameOne
import net.iegy.mofile.ui.shareEntries
import net.iegy.mofile.ui.sendToJisr
import net.iegy.mofile.ui.trashEntries

/**
 * S03/S05/S06. One pane on compact windows, with a quick switch between the last two folders.
 * From 840dp (and when the user keeps the option on) two panes side by side, each with its own folder,
 * history, selection and scroll. Copy/move from one pane offers the other pane's folder for review first.
 * Pane state lives in two view models, so rotation and window resizing keep both panes as they were.
 */
@Composable
fun BrowseScreen(tabs: TabsVm, pane1: BrowserVm, wide: Boolean, twoPane: Boolean) {
    val c = LocalC.current
    val open0 by tabs.tabs.collectAsState()
    val pane0 = open0.current
    var active by rememberSaveable { mutableIntStateOf(0) }
    val activeVm = if (active == 1) pane1 else pane0
    val open by c.ui.openLocation.collectAsState()
    LaunchedEffect(open) {
        val ref = open ?: return@LaunchedEffect
        c.ui.openLocation.value = null
        activeVm.open(ref)
    }
    val s0 by pane0.state.collectAsState()
    val s1 by pane1.state.collectAsState()
    val anySelection = if (twoPane) s0.selection.isNotEmpty() || s1.selection.isNotEmpty() else (if (active == 1) s1 else s0).selection.isNotEmpty()
    LaunchedEffect(anySelection) { c.ui.selecting.value = anySelection }
    DisposableEffect(Unit) { onDispose { c.ui.selecting.value = false } }
    if (!twoPane) {
        // On a narrow window the pane that was active keeps showing, so nothing is lost when a window shrinks.
        key(activeVm) { BrowserPane(activeVm, tabs.takeIf { activeVm === pane0 }, isActive = true, other = null, wide = wide, onActivate = {}) }
    } else {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) { key(pane0) { BrowserPane(pane0, tabs, active == 0, pane1, wide) { active = 0 } } }
            VerticalDivider()
            Box(Modifier.weight(1f).fillMaxHeight()) { BrowserPane(pane1, null, active == 1, pane0, wide) { active = 1 } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPane(vm: BrowserVm, tabs: TabsVm?, isActive: Boolean, other: BrowserVm?, wide: Boolean, onActivate: () -> Unit) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by vm.state.collectAsState()
    val prefs by c.settings.prefs.collectAsState()
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val highlight by c.ui.highlight.collectAsState()
    val clip by c.ui.clip.collectAsState()
    val list = st.shown
    val selecting = st.selection.isNotEmpty()
    val pick = rememberFolderPicker { vm.open(it.rootRef) }

    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var selMenu by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Entry?>(null) }
    var zipping by remember { mutableStateOf<List<Entry>?>(null) }
    var confirmPermanent by remember { mutableStateOf<List<Entry>?>(null) }
    var notRecoverable by remember { mutableStateOf<List<Entry>?>(null) }
    var flash by remember { mutableStateOf<String?>(null) }

    val returnToSearch by c.ui.returnToSearch.collectAsState()
    BackHandler(enabled = isActive && (selecting || st.location != null || returnToSearch)) {
        when {
            selecting -> vm.clearSelection()
            returnToSearch -> { c.ui.returnToSearch.value = false; nav.popBackStack() }
            else -> vm.back()
        }
    }
    LaunchedEffect(Unit) { if (st.location != null) vm.reload() }
    LaunchedEffect(Unit) { c.ui.changed.collect { keys -> if (vm.state.value.location?.key() in keys) vm.reload() } }

    val listState = remember(st.location) { vm.savedScroll(st.location).let { LazyListState(it.first, it.second) } }
    val gridState = remember(st.location) { vm.savedScroll(st.location).let { LazyGridState(it.first, it.second) } }
    DisposableEffect(st.location, prefs.grid) {
        val loc = st.location
        onDispose {
            if (prefs.grid) vm.saveScroll(loc, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
            else vm.saveScroll(loc, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }
    LaunchedEffect(highlight, list) {
        val h = highlight ?: return@LaunchedEffect
        val i = list.indexOfFirst { it.ref.key() == h }
        if (i >= 0) {
            if (prefs.grid) gridState.scrollToItem(i) else listState.scrollToItem(i)
            flash = h
            try { delay(2000) } finally { flash = null }
            c.ui.highlight.compareAndSet(h, null)
        }
    }

    fun selected() = vm.selected()
    fun copyMove(mode: DestMode) {
        val refs = selected().map { it.ref }
        val preset = other?.state?.value?.location
        c.ui.dest.value = DestRequest(mode, refs, presetDest = preset)
        vm.clearSelection()
        nav.navigate(Routes.DEST)
    }
    /** With two panes the other one is the obvious place. Otherwise the files wait for Paste, wherever that will be. */
    fun pickUp(move: Boolean) {
        if (other?.state?.value?.location != null) { copyMove(if (move) DestMode.MOVE else DestMode.COPY); return }
        c.ui.clip.value = Clip(move, selected())
        vm.clearSelection()
    }
    fun newTab(ref: NodeRef?) { if (tabs?.open(ref) == false) c.ui.message.value = ctx.getString(R.string.tab_limit) }
    fun trashSelected() {
        val items = selected()
        vm.clearSelection()
        c.scope.launch {
            val left = c.trashEntries(ctx, items)
            vm.reload()
            if (left.isNotEmpty()) notRecoverable = left
        }
    }

    val activate by rememberUpdatedState(onActivate)
    val activeLabel = stringResource(R.string.pane_active)
    val inactiveLabel = stringResource(R.string.pane_inactive)
    val paneModifier = if (other == null) Modifier else Modifier
        .border(if (isActive) 2.dp else 1.dp, if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
        .semantics { stateDescription = if (isActive) activeLabel else inactiveLabel }
        // Any touch inside the other pane makes it the active one, without swallowing the touch itself.
        .pointerInput(isActive) {
            if (!isActive) awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); activate() }
        }
    Column(Modifier.fillMaxSize().then(paneModifier)) {
        if (selecting) {
            TopAppBar(
                navigationIcon = { IconButton(vm::clearSelection) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) } },
                title = { Text(pluralStringResource(R.plurals.selected_n, st.selection.size, st.selection.size)) },
                actions = {
                    IconButton({ vm.selectAll(list) }) { Icon(Icons.Filled.SelectAll, stringResource(R.string.select_all)) }
                    IconButton({ selMenu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                    DropdownMenu(selMenu, { selMenu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.invert_selection)) }, { selMenu = false; vm.invert(list) })
                        val sel = selected()
                        if (sel.size == 1) {
                            DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { selMenu = false; renaming = sel.first() })
                            DropdownMenuItem({ Text(stringResource(R.string.properties)) }, { selMenu = false; c.ui.viewer.value = sel.first(); c.ui.viewerList.value = emptyList(); c.ui.viewerInfo.value = true; vm.clearSelection(); nav.navigate(Routes.VIEWER) })
                            if (sel.first().isDirectory && tabs != null) DropdownMenuItem({ Text(stringResource(R.string.tab_open_in)) }, { selMenu = false; vm.clearSelection(); newTab(sel.first().ref) })
                            if (sel.first().isDirectory) DropdownMenuItem({ Text(stringResource(R.string.pin_folder)) }, { selMenu = false; scope.launch { c.pinFolder(ctx, sel.first()) }; vm.clearSelection() })
                        }
                        if (sel.size > 1) DropdownMenuItem({ Text(stringResource(R.string.batch_rename)) }, {
                            selMenu = false; c.ui.toolRefs.value = sel; vm.clearSelection(); nav.navigate(Routes.RENAME)
                        })
                        DropdownMenuItem({ Text(stringResource(R.string.copy_to)) }, { selMenu = false; copyMove(DestMode.COPY) })
                        DropdownMenuItem({ Text(stringResource(R.string.move_to)) }, { selMenu = false; copyMove(DestMode.MOVE) })
                        DropdownMenuItem({ Text(stringResource(R.string.vault_move_in)) }, { selMenu = false; vm.clearSelection(); c.ui.vaultPending.value = sel; nav.navigate(Routes.VAULT) }, leadingIcon = { Icon(Icons.Filled.Lock, null) })
                        DropdownMenuItem({ Text(stringResource(R.string.zip_create)) }, { selMenu = false; zipping = sel })
                        DropdownMenuItem({ Text(stringResource(R.string.share)) }, { selMenu = false; scope.launch { c.shareEntries(ctx, sel) } })
                        DropdownMenuItem({ Text(stringResource(R.string.send_jisr)) }, { selMenu = false; scope.launch { c.sendToJisr(ctx, sel) } }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Send, null) })
                        HorizontalDivider()
                        DropdownMenuItem(
                            { Text(stringResource(R.string.delete_permanently), color = MaterialTheme.colorScheme.error) },
                            { selMenu = false; confirmPermanent = sel },
                        )
                    }
                },
            )
        } else {
            val title = st.crumbs.lastOrNull()?.second ?: stringResource(R.string.nav_browse)
            TopAppBar(
                navigationIcon = { if (st.location != null) IconButton({ vm.up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.up)) } },
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton({ c.ui.searchText.value = ""; nav.navigate(Routes.SEARCH) }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
                    if (other == null || isActive) {
                        OpsAction()
                        if (wide) IconButton({ c.settings.update { it.copy(twoPane = !it.twoPane) } }) {
                            Icon(Icons.Filled.VerticalSplit, stringResource(if (other == null) R.string.two_panes else R.string.one_pane))
                        }
                    }
                    if (st.location != null) {
                        IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.sort)) }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            SortBy.entries.forEach { sb ->
                                DropdownMenuItem(
                                    { Text(stringResource(sortLabel(sb)) + if (prefs.sortBy == sb) (if (prefs.descending) " ↓" else " ↑") else "") },
                                    { sortMenu = false; c.settings.update { p -> if (p.sortBy == sb) p.copy(descending = !p.descending) else p.copy(sortBy = sb, descending = sb != SortBy.NAME) } },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem({ Text(stringResource(if (prefs.foldersFirst) R.string.folders_mixed else R.string.folders_first)) }, { sortMenu = false; c.settings.update { it.copy(foldersFirst = !it.foldersFirst) } })
                        }
                        IconButton({ moreMenu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                        DropdownMenu(moreMenu, { moreMenu = false }) {
                            if (tabs != null) DropdownMenuItem({ Text(stringResource(R.string.tab_new)) }, { moreMenu = false; newTab(null) }, leadingIcon = { Icon(Icons.Filled.Tab, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.new_folder)) }, { moreMenu = false; newFolder = true }, leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) })
                            DropdownMenuItem(
                                { Text(stringResource(if (prefs.grid) R.string.view_list else R.string.view_grid)) },
                                { moreMenu = false; c.settings.update { it.copy(grid = !it.grid) } },
                                leadingIcon = { Icon(if (prefs.grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, null) },
                            )
                            DropdownMenuItem({ Text(stringResource(if (prefs.showHidden) R.string.hide_hidden else R.string.show_hidden)) }, { moreMenu = false; c.settings.update { it.copy(showHidden = !it.showHidden) } })
                            DropdownMenuItem({ Text(stringResource(R.string.refresh)) }, { moreMenu = false; vm.reload() }, leadingIcon = { Icon(Icons.Filled.Refresh, null) })
                        }
                    }
                },
            )
            if (tabs != null) TabStrip(tabs)
            val target = st.switchTarget
            if (st.crumbs.size > 1 || target != null) Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The quick switch stays put; the path beside it scrolls so the current folder is always in view.
                if (target != null) {
                    val name = target.label ?: stringResource(if (target.ref == null) R.string.places else R.string.previous_folder)
                    val desc = stringResource(R.string.switch_to, name)
                    AssistChip(
                        onClick = { onActivate(); vm.switchBack() },
                        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Filled.SwapHoriz, null) },
                        modifier = Modifier.widthIn(max = 160.dp).semantics { contentDescription = desc },
                    )
                    if (st.crumbs.size > 1) VerticalDivider(Modifier.height(24.dp).padding(horizontal = 8.dp))
                }
                if (st.crumbs.size > 1) {
                    val crumbScroll = rememberScrollState()
                    LaunchedEffect(st.crumbs, crumbScroll.maxValue) { crumbScroll.scrollTo(crumbScroll.maxValue) }
                    Row(Modifier.weight(1f).horizontalScroll(crumbScroll), verticalAlignment = Alignment.CenterVertically) {
                        st.crumbs.forEachIndexed { i, (ref, label) ->
                            if (i > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton({ vm.open(ref) }, enabled = i < st.crumbs.lastIndex) { Text(label, maxLines = 1) }
                        }
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                st.location == null -> PlacesList(sources, onOpen = { vm.open(it) }, onAdd = pick, onRelink = { nav.navigate(Routes.SOURCES) })
                st.loading && st.entries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                st.error != null -> EmptyState(
                    Icons.Filled.Warning,
                    errorText(ctx, st.error),
                    if (st.error == ErrorCode.ACCESS_DENIED) stringResource(R.string.relink_body) else null,
                ) {
                    if (st.error == ErrorCode.ACCESS_DENIED) Button({ nav.navigate(Routes.SOURCES) }) { Text(stringResource(R.string.relink)) }
                    else Button(vm::reload) { Text(stringResource(R.string.retry)) }
                }
                list.isEmpty() -> EmptyState(Icons.Filled.FolderOff, stringResource(R.string.folder_empty), if (!prefs.showHidden && st.entries.any { it.hidden && !net.iegy.mofile.storage.engine.TrashManager.isOwnFolder(it.name) }) stringResource(R.string.folder_has_hidden) else null)
                else -> {
                    val compact = prefs.density == Density.COMPACT
                    val onClick: (Entry) -> Unit = { e ->
                        onActivate()
                        if (selecting) vm.toggle(e) else c.openEntry(nav, e, list) { vm.open(it.ref) }
                    }
                    val onLong: (Entry) -> Unit = { e -> onActivate(); if (selecting) vm.rangeTo(e, list) else vm.toggle(e) }
                    if (prefs.grid) {
                        LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.fillMaxSize(), state = gridState) {
                            items(list, key = { it.ref.key() }, contentType = { if (it.isDirectory) 0 else 1 }) { e ->
                                FileCell(e, c.actions.imageModelSync(st.source, e), e.ref.key() in st.selection || e.ref.key() == flash, { onClick(e) }, { onLong(e) })
                            }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), state = listState) {
                            items(list, key = { it.ref.key() }, contentType = { if (it.isDirectory) 0 else 1 }) { e ->
                                FileRow(e, c.actions.imageModelSync(st.source, e), e.ref.key() in st.selection || e.ref.key() == flash, compact, onClick = { onClick(e) }, onLongClick = { onLong(e) })
                            }
                        }
                    }
                }
            }
        }

        if (selecting) BottomAppBar(Modifier.navigationBarsPadding()) {
            SelAction(Icons.Filled.ContentCopy, R.string.copy) { pickUp(move = false) }
            SelAction(Icons.Filled.ContentCut, if (other?.state?.value?.location != null) R.string.move else R.string.cut) { pickUp(move = true) }
            SelAction(Icons.Filled.ShoppingBasket, R.string.to_basket) { val s = selected(); vm.clearSelection(); scope.launch { c.addToBasket(ctx, s) } }
            SelAction(Icons.Filled.Share, R.string.share) { val s = selected(); scope.launch { c.shareEntries(ctx, s) } }
            SelAction(Icons.Filled.Delete, R.string.to_trash) { trashSelected() }
        } else if (isActive) clip?.let { held ->
            PasteBar(held, canPaste = st.location != null && st.error == null) { st.location?.let { here -> c.paste(ctx, nav, held, here) } }
        }
    }

    if (newFolder) st.location?.let { parent ->
        NameDialog(
            title = stringResource(R.string.new_folder), initial = stringResource(R.string.new_folder_default), confirm = stringResource(R.string.create), selectBaseName = false,
            validate = { nameError(ctx, c.actions.nameProblem(parent, it)) },
            onDismiss = { newFolder = false },
        ) { name ->
            newFolder = false
            c.scope.launch {
                when (val r = c.actions.createFolder(parent, name)) {
                    is StorageResult.Ok -> { c.foldersChanged(listOf(parent)); c.ui.highlight.value = r.value.ref.key() }
                    is StorageResult.Failure -> c.ui.message.value = errorText(ctx, r.code)
                    is StorageResult.Unsupported -> c.ui.message.value = ctx.getString(R.string.err_unsupported)
                }
            }
        }
    }
    renaming?.let { e ->
        NameDialog(
            title = stringResource(R.string.rename), initial = e.name, confirm = stringResource(R.string.rename), selectBaseName = !e.isDirectory,
            validate = { n -> if (n == e.name) null else e.parent?.let { nameError(ctx, c.actions.nameProblem(it, n, except = e.ref)) } },
            onDismiss = { renaming = null },
        ) { n ->
            renaming = null
            vm.clearSelection()
            if (n != e.name) c.scope.launch { if (c.renameOne(ctx, e, n)) vm.reload() }
        }
    }
    zipping?.let { items ->
        val parent = st.location
        val def = if (items.size == 1) net.iegy.mofile.core.naming.FileNames.split(items.first().name).first else (st.crumbs.lastOrNull()?.second ?: "archive")
        if (parent != null) NameDialog(
            title = stringResource(R.string.zip_create), initial = "$def.zip", confirm = stringResource(R.string.create),
            validate = { nameError(ctx, net.iegy.mofile.core.naming.FileNames.validate(it)) },
            onDismiss = { zipping = null },
        ) { name ->
            zipping = null
            vm.clearSelection()
            val total = if (items.any { it.isDirectory }) null else items.sumOf { it.size ?: 0L }
            val started = c.archives.create(items.map { it.ref }, parent, name, total) { r ->
                c.foldersChanged(listOf(parent))
                c.ui.message.value = if (r.ok) ctx.getString(R.string.zip_done, r.result?.name ?: name) else errorText(ctx, r.code)
                r.result?.let { c.ui.highlight.value = it.ref.key() }
            }
            if (!started) c.ui.message.value = ctx.getString(R.string.archive_busy)
        }
    }
    confirmPermanent?.let { items ->
        ConfirmDialog(
            title = pluralStringResource(R.plurals.delete_permanent_title, items.size, items.size),
            body = stringResource(R.string.delete_permanent_body),
            confirm = stringResource(R.string.delete_permanently), danger = true,
            onDismiss = { confirmPermanent = null },
        ) {
            confirmPermanent = null
            vm.clearSelection()
            c.scope.launch { c.deletePermanently(ctx, items); vm.reload() }
        }
    }
    notRecoverable?.let { items ->
        ConfirmDialog(
            title = pluralStringResource(R.plurals.not_recoverable_title, items.size, items.size),
            body = stringResource(R.string.not_recoverable_body),
            confirm = stringResource(R.string.delete_permanently), danger = true,
            onDismiss = { notRecoverable = null },
        ) {
            notRecoverable = null
            c.scope.launch { c.deletePermanently(ctx, items); vm.reload() }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SelAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null)
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

fun sortLabel(s: SortBy): Int = when (s) {
    SortBy.NAME -> R.string.sort_name
    SortBy.SIZE -> R.string.sort_size
    SortBy.DATE -> R.string.sort_date
    SortBy.TYPE -> R.string.sort_type
}

@Composable
fun PlacesList(sources: List<net.iegy.mofile.core.model.Source>, onOpen: (NodeRef) -> Unit, onAdd: () -> Unit, onRelink: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(sources, key = { it.id }) { s ->
            val ok = s.accessState == AccessState.GRANTED
            ListItem(
                headlineContent = { Text(s.label) },
                supportingContent = { if (!ok) Text(stringResource(R.string.place_needs_relink), color = MaterialTheme.colorScheme.error) },
                leadingContent = { Icon(if (ok) Icons.Filled.SdStorage else Icons.Filled.Warning, null) },
                modifier = Modifier.clickable { if (ok) onOpen(s.rootRef) else onRelink() },
            )
        }
        item {
            ListItem(
                headlineContent = { Text(stringResource(R.string.add_folder)) },
                supportingContent = { Text(stringResource(R.string.add_folder_desc)) },
                leadingContent = { Icon(Icons.Filled.Add, null) },
                modifier = Modifier.clickable(onClick = onAdd),
            )
        }
    }
}
