package net.iegy.mofile.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.naming.NaturalOrder
import net.iegy.mofile.core.ops.ConflictPolicy
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.core.suggest.DestinationRanker
import net.iegy.mofile.core.suggest.DestinationUse
import net.iegy.mofile.core.suggest.SuggestionReason
import net.iegy.mofile.storage.engine.Blocker
import net.iegy.mofile.storage.engine.ItemProblem
import net.iegy.mofile.storage.engine.PreflightReport
import net.iegy.mofile.storage.engine.TrashManager
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.NameDialog
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.errorText
import net.iegy.mofile.ui.foldersChanged
import net.iegy.mofile.ui.nameError
import net.iegy.mofile.ui.openInBrowser

private data class Pick(val ref: NodeRef, val label: String, val reason: SuggestionReason?)

/** S06: choose a destination, then review (count, size, space, conflicts) before anything starts. */
@Composable
fun DestinationScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val req by c.ui.dest.collectAsState()
    val r = req ?: run {
        // Also reached while this screen fades out after closing itself: closing again would take the folder behind it too.
        LaunchedEffect(Unit) { if (nav.currentDestination?.route == Routes.DEST) nav.popBackStack() }
        return
    }
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val prefs by c.settings.prefs.collectAsState()

    var location by remember { mutableStateOf<NodeRef?>(null) }
    var crumbs by remember { mutableStateOf<List<Pair<NodeRef, String>>>(emptyList()) }
    var folders by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var suggestions by remember { mutableStateOf<List<Pick>>(emptyList()) }
    var newFolder by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<PreflightReport?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var policy by remember { mutableStateOf(ConflictPolicy.KEEP_BOTH) }
    val decisions = remember { mutableStateMapOf<String, ConflictPolicy>() }
    var verify by remember { mutableStateOf(prefs.verifyFull) }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    var restoreSource by remember { mutableStateOf<String?>(null) }
    val title = stringResource(
        when (r.mode) {
            DestMode.COPY -> R.string.dest_copy_title
            DestMode.MOVE -> R.string.dest_move_title
            DestMode.RESTORE -> R.string.dest_restore_title
            DestMode.EXTRACT -> R.string.dest_extract_title
            DestMode.VAULT_OUT -> R.string.vault_out_title
            DestMode.ZIP_CREATE -> R.string.dest_zip_title
        },
    )

    var listing by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var planning by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun load(ref: NodeRef?) {
        listing?.cancel()
        planning?.cancel()
        location = ref
        crumbs = emptyList()
        folders = emptyList()
        if (ref == null) return
        listing = scope.launch {
            crumbs = c.actions.breadcrumb(ref)
            folders = when (val l = c.actions.list(ref)) {
                is StorageResult.Ok -> l.value.filter { it.isDirectory && !TrashManager.isOwnFolder(it.name) && (prefs.showHidden || !it.hidden) }
                    .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                else -> emptyList()
            }
        }
    }

    fun review(dest: NodeRef) {
        if (busy) return
        listing?.cancel()
        planning?.cancel()
        location = dest
        when (r.mode) {
            DestMode.COPY, DestMode.MOVE -> {
                reviewing = true
                report = null
                decisions.clear()
                planning = scope.launch { report = c.engine.preflight(if (r.mode == DestMode.COPY) OpKind.COPY else OpKind.MOVE, r.refs, dest) }
            }
            DestMode.RESTORE -> scope.launch {
                val id = r.trashRecordId ?: return@launch
                busy = true
                val res = c.trash.restore(id, dest)
                busy = false
                c.ui.dest.value = null
                c.ui.message.value = if (res.finalName != null) ctx.getString(R.string.restored_as, res.finalName) else errorText(ctx, res.code)
                c.foldersChanged(listOf(dest))
                nav.popBackStack()
            }
            DestMode.VAULT_OUT -> {
                c.vault.restore(ctx, r.vaultIds, dest)
                c.ui.dest.value = null
                nav.popBackStack()
            }
            DestMode.EXTRACT, DestMode.ZIP_CREATE -> {
                val zip = r.zipSource ?: return
                val folderName = FileNames.split(zip.name).first.replace(Regex("\\.part\\d+$", RegexOption.IGNORE_CASE), "").ifBlank { "archive" }
                val started = c.archives.extract(zip, r.zipEntries.toSet().ifEmpty { null }, dest, folderName, c.ui.zipPassword.value) { res ->
                    if (res.code == net.iegy.mofile.core.backend.ErrorCode.PASSWORD) { c.ui.zipPassword.value = null; c.ui.zipPasswordWrong.value = true }
                    c.foldersChanged(listOf(dest))
                    c.ui.message.value = when {
                        res.ok && res.rejected.isEmpty() -> ctx.getString(R.string.zip_extracted, res.written)
                        res.ok -> ctx.getString(R.string.zip_extracted_skipped, res.written, res.rejected.size)
                        else -> errorText(ctx, res.code)
                    }
                    res.result?.let { c.ui.highlight.value = null; c.ui.openLocation.value = it.ref }
                }
                if (!started) { c.ui.message.value = ctx.getString(R.string.archive_busy); return }
                c.ui.dest.value = null
                nav.popBackStack()
            }
        }
    }

    LaunchedEffect(r) {
        restoreSource = r.trashRecordId?.let { c.db.trash().get(it)?.sourceId }
        if (r.presetDest != null) review(r.presetDest)
        else {
            val first = r.refs.firstOrNull() ?: r.zipSource?.ref
            val cat: Category? = r.refs.take(20).mapNotNull { (c.actions.stat(it) as? StorageResult.Ok)?.value }
                .map { FileNames.category(it.name, it.mime, it.isDirectory) }.distinct().singleOrNull()
            val granted = c.sources.all().filter { it.accessState == AccessState.GRANTED }.map { it.id }.toSet()
            val pinned = c.db.destinations().pinned()
            val hist = if (prefs.learnDestinations) c.destinations.all() else emptyList()
            val labels = HashMap<String, String>()
            val uses = ArrayList<DestinationUse>()
            pinned.forEach { p -> labels[p.refKey] = p.label; uses += DestinationUse(p.refKey, null, 0, p.createdAt, true, p.sourceId in granted) }
            hist.forEach { h ->
                labels.putIfAbsent(h.destKey, h.label)
                val ref = NodeRef.fromKey(h.destKey)
                uses += DestinationUse(h.destKey, runCatching { Category.valueOf(h.category) }.getOrNull(), h.count, h.lastUsed, false, ref != null && ref.sourceId in granted)
            }
            suggestions = DestinationRanker.suggest(uses, cat, max = 4)
                .filter { s -> r.mode != DestMode.RESTORE || NodeRef.fromKey(s.destKey)?.sourceId == restoreSource }
                .mapNotNull { s -> NodeRef.fromKey(s.destKey)?.let { Pick(it, labels[s.destKey] ?: it.id, s.reason) } }
            // Start where the items are (parent of the first one) so "same folder, other name" stays one tap away.
            val startRef = first?.let { (c.actions.stat(it) as? StorageResult.Ok)?.value?.parent }
            load(if (r.mode == DestMode.RESTORE) startRef ?: restoreSource?.let { id -> c.sources.get(id)?.rootRef } else startRef)
        }
    }

    BackHandler(enabled = reviewing || location != null) {
        if (busy) return@BackHandler
        if (reviewing && r.presetDest == null) reviewing = false
        else if (reviewing) { c.ui.dest.value = null; nav.popBackStack() }
        else load(crumbs.dropLast(1).lastOrNull()?.first)
    }

    Column(Modifier.fillMaxSize()) {
        MoTopBar(title, onBack = { c.ui.dest.value = null; nav.popBackStack() }, actions = {
            if (!reviewing && location != null) IconButton({ newFolder = true }) { Icon(Icons.Filled.CreateNewFolder, stringResource(R.string.new_folder)) }
        })
        if (reviewing) {
            ReviewPane(
                report = report, mode = r.mode, policy = policy, onPolicy = { policy = it }, decisions = decisions,
                verify = verify, onVerify = { verify = it }, busy = busy,
                onBack = { if (r.presetDest == null) reviewing = false else { c.ui.dest.value = null; nav.popBackStack() } },
            ) { rep ->
                if (busy || rep.dest != location) return@ReviewPane
                busy = true
                scope.launch {
                    val opId = c.engine.enqueue(rep, if (policy == ConflictPolicy.ASK) ConflictPolicy.KEEP_BOTH else policy, decisions.toMap(), verify)
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        notif.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    c.ops.submit(opId)
                    c.ui.dest.value = null
                    busy = false
                    nav.popBackStack()
                    nav.navigate(Routes.OPS) { launchSingleTop = true }
                }
            }
            return@Column
        }
        if (location != null && crumbs.isNotEmpty()) {
            Text(crumbs.joinToString(" › ") { it.second }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (location == null) {
                if (suggestions.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.dest_suggested)) }
                    items(suggestions, key = { "s" + it.ref.key() }) { p ->
                        ListItem(
                            headlineContent = { Text(p.label) },
                            supportingContent = { Text(stringResource(reasonLabel(p.reason))) },
                            leadingContent = { Icon(if (p.reason == SuggestionReason.PINNED) Icons.Filled.PushPin else Icons.Filled.History, null) },
                            modifier = Modifier.clickable { load(p.ref) },
                        )
                    }
                    item { HorizontalDivider() }
                }
                item { SectionTitle(stringResource(R.string.home_places)) }
                items(sources.filter { it.accessState == AccessState.GRANTED && (restoreSource == null || it.id == restoreSource) }, key = { it.id }) { s ->
                    ListItem(headlineContent = { Text(s.label) }, leadingContent = { Icon(Icons.Filled.Folder, null) }, modifier = Modifier.clickable { load(s.rootRef) })
                }
            } else {
                if (folders.isEmpty()) item { EmptyState(Icons.Filled.Folder, stringResource(R.string.dest_no_subfolders)) }
                items(folders, key = { it.ref.key() }) { f ->
                    ListItem(headlineContent = { Text(f.name) }, leadingContent = { Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { load(f.ref) })
                }
            }
        }
        val here = location
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ c.ui.dest.value = null; nav.popBackStack() }, Modifier.weight(1f)) { Text(stringResource(R.string.cancel)) }
                Button({ here?.let { review(it) } }, Modifier.weight(1f), enabled = here != null && !busy) {
                    Text(
                        stringResource(
                            when (r.mode) {
                                DestMode.COPY -> R.string.copy_here
                                DestMode.MOVE -> R.string.move_here
                                DestMode.RESTORE, DestMode.VAULT_OUT -> R.string.restore_here
                                else -> R.string.extract_here
                            },
                        ),
                    )
                }
            }
        }
    }

    if (newFolder) location?.let { parent ->
        NameDialog(
            stringResource(R.string.new_folder), stringResource(R.string.new_folder_default), stringResource(R.string.create), selectBaseName = false,
            validate = { nameError(ctx, c.actions.nameProblem(parent, it)) }, onDismiss = { newFolder = false },
        ) { name ->
            newFolder = false
            scope.launch {
                when (val res = c.actions.createFolder(parent, name)) {
                    is StorageResult.Ok -> { c.indexer.refreshFolder(parent); load(res.value.ref) }
                    is StorageResult.Failure -> c.ui.message.value = errorText(ctx, res.code)
                    is StorageResult.Unsupported -> c.ui.message.value = ctx.getString(R.string.err_unsupported)
                }
            }
        }
    }
}

private fun reasonLabel(r: SuggestionReason?): Int = when (r) {
    SuggestionReason.PINNED -> R.string.reason_pinned
    SuggestionReason.FREQUENT_FOR_TYPE -> R.string.reason_frequent
    SuggestionReason.LAST_USED_FOR_TYPE -> R.string.reason_last
    SuggestionReason.RECENT, null -> R.string.reason_recent
}

@Composable
private fun ReviewPane(
    report: PreflightReport?,
    mode: DestMode,
    policy: ConflictPolicy,
    onPolicy: (ConflictPolicy) -> Unit,
    decisions: MutableMap<String, ConflictPolicy>,
    verify: Boolean,
    onVerify: (Boolean) -> Unit,
    busy: Boolean,
    onBack: () -> Unit,
    onStart: (PreflightReport) -> Unit,
) {
    val ctx = LocalContext.current
    if (report == null) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            CircularProgressIndicator()
            Text(stringResource(R.string.review_checking), Modifier.padding(16.dp))
        }
        return
    }
    val conflicts = report.conflicts
    val problems = report.items.filter { it.problem != null }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.review_to, report.destLabel), style = MaterialTheme.typography.titleMedium)
                    Text(pluralStringResource(R.plurals.review_files, report.fileCount, report.fileCount) + " · " + pluralStringResource(R.plurals.review_folders, report.folderCount, report.folderCount))
                    Text(stringResource(R.string.review_size, Fmt.size(ctx, report.totalBytes)))
                    if (report.needsSpace) Text(stringResource(R.string.review_free, Fmt.size(ctx, report.freeBytes)))
                    if (report.truncated) Text(stringResource(R.string.review_truncated), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (mode == DestMode.MOVE) Text(stringResource(R.string.review_move_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            report.blockers.forEach { b ->
                item {
                    ListItem(
                        headlineContent = { Text(stringResource(blockerLabel(b)), color = MaterialTheme.colorScheme.error) },
                        leadingContent = { Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error) },
                    )
                }
            }
            if (conflicts.isNotEmpty()) {
                item { SectionTitle(pluralStringResource(R.plurals.review_conflicts, conflicts.size, conflicts.size)) }
                item {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(policy == ConflictPolicy.KEEP_BOTH, { onPolicy(ConflictPolicy.KEEP_BOTH) }, { Text(stringResource(R.string.policy_keep_both)) })
                        FilterChip(policy == ConflictPolicy.SKIP, { onPolicy(ConflictPolicy.SKIP) }, { Text(stringResource(R.string.policy_skip)) })
                        FilterChip(policy == ConflictPolicy.ASK, { onPolicy(ConflictPolicy.ASK) }, { Text(stringResource(R.string.policy_each)) })
                    }
                }
                item { Text(stringResource(R.string.policy_no_replace), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (policy == ConflictPolicy.ASK) items(conflicts, key = { it.ref.key() }) { p ->
                    val d = decisions[p.ref.key()] ?: ConflictPolicy.KEEP_BOTH
                    ListItem(
                        headlineContent = { Text(p.name) },
                        supportingContent = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(d == ConflictPolicy.KEEP_BOTH, { decisions[p.ref.key()] = ConflictPolicy.KEEP_BOTH }, { Text(stringResource(R.string.policy_keep_both)) })
                                FilterChip(d == ConflictPolicy.SKIP, { decisions[p.ref.key()] = ConflictPolicy.SKIP }, { Text(stringResource(R.string.policy_skip)) })
                            }
                        },
                    )
                }
            }
            if (problems.isNotEmpty()) {
                item { SectionTitle(pluralStringResource(R.plurals.review_problems, problems.size, problems.size)) }
                items(problems, key = { "p" + it.ref.key() }) { p ->
                    ListItem(headlineContent = { Text(p.name) }, supportingContent = { Text(stringResource(problemLabel(p.problem))) })
                }
            }
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.verify_full)) },
                    supportingContent = { Text(stringResource(R.string.verify_full_desc)) },
                    trailingContent = { Switch(verify, onVerify) },
                )
            }
        }
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onBack, Modifier.weight(1f)) { Text(stringResource(R.string.back)) }
                Button(
                    { onStart(report) }, Modifier.weight(1f),
                    enabled = !busy && report.blockers.isEmpty() && report.runnable.isNotEmpty(),
                ) { Text(stringResource(if (mode == DestMode.MOVE) R.string.move_here else R.string.copy_here)) }
            }
        }
    }
}

private fun blockerLabel(b: Blocker): Int = when (b) {
    Blocker.DEST_UNAVAILABLE -> R.string.blocker_unavailable
    Blocker.DEST_READ_ONLY -> R.string.blocker_read_only
    Blocker.DEST_NOT_FOLDER -> R.string.blocker_not_folder
    Blocker.NO_SPACE -> R.string.blocker_no_space
    Blocker.NOTHING_TO_DO -> R.string.blocker_nothing
}

private fun problemLabel(p: ItemProblem?): Int = when (p) {
    ItemProblem.NOT_FOUND -> R.string.err_not_found
    ItemProblem.ACCESS_DENIED -> R.string.err_access
    ItemProblem.UNAVAILABLE -> R.string.err_unavailable
    ItemProblem.INSIDE_SELF -> R.string.err_inside_self
    ItemProblem.UNKNOWN_RELATION -> R.string.problem_unknown_relation
    ItemProblem.SAME_FOLDER -> R.string.problem_same_folder
    null -> R.string.err_io
}
