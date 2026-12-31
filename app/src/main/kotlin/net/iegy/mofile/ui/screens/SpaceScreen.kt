package net.iegy.mofile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.analysis.ScanFile
import net.iegy.mofile.core.dup.DupGroup
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.data.SpaceView
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.CapacityBar
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.InfoCard
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.OpsAction
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.trashEntries

private enum class FileFilter { LARGEST, LARGE, OLD_DOWNLOADS }

/** S09: space by place, largest folders/files, old downloads and confirmed duplicates. Every row opens for review. */
@Composable
fun SpaceScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by c.settings.prefs.collectAsState()
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val granted = sources.filter { it.accessState == AccessState.GRANTED }
    val idx by c.indexer.state.collectAsState()
    var filter by remember { mutableStateOf(FileFilter.LARGEST) }
    var only by remember { mutableStateOf<String?>(null) }
    var view by remember { mutableStateOf<SpaceView?>(null) }
    var caps by remember { mutableStateOf<Map<String, Capacity>>(emptyMap()) }
    var dups by remember { mutableStateOf<List<DupGroup>?>(null) }
    var dupJob by remember { mutableStateOf<Job?>(null) }
    val dupProgress by c.spaceTools.dupProgress.collectAsState()
    var openGroup by remember { mutableStateOf<DupGroup?>(null) }
    val covered = remember(granted, only) { Identity.coverage(granted, only) }
    val ids = covered.map { it.id }
    val indexing = ids.any { idx[it]?.running == true }
    LaunchedEffect(ids) { ids.forEach { c.indexer.scanOncePerLaunch(it) } }
    LaunchedEffect(ids, indexing, ids.map { idx[it]?.finishedAt }, prefs.oldDays, prefs.largeMb) {
        dupJob?.cancel()
        openGroup = null
        dups = null
        view = null
        if (indexing || ids.isEmpty()) return@LaunchedEffect
        caps = covered.associate { it.id to capacityOf(c, it) }
        view = c.spaceTools.report(ids, prefs.oldDays, prefs.largeMb)
    }

    fun openFile(f: ScanFile) {
        val r = view?.rows?.get(f.key) ?: return
        val parent = r.parentKey?.let { NodeRef.fromKey(it) } ?: return
        c.openInBrowser(nav, parent, f.key, fromSearch = true)
    }

    Scaffold(topBar = { MoTopBar(stringResource(R.string.nav_space), back = false, actions = {
        IconButton({ c.indexer.scanAll(force = true) }) { Icon(Icons.Filled.Refresh, stringResource(R.string.space_rescan)) }
        OpsAction()
    }) }) { pad ->
        if (granted.isEmpty()) {
            Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.PieChart, stringResource(R.string.space_no_places), stringResource(R.string.home_no_places_body)) }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(only == null, { only = null }, { Text(stringResource(R.string.search_all_places)) })
                    granted.forEach { s -> FilterChip(only == s.id, { only = s.id }, { Text(s.label) }) }
                }
            }
            items(covered, key = { "cap" + it.id }) { s ->
                val cap = caps[s.id]
                InfoCard {
                    Text(s.label, style = MaterialTheme.typography.titleMedium)
                    if (cap?.total != null && cap.free != null) {
                        Text(stringResource(R.string.capacity_fmt, Fmt.size(ctx, cap.free), Fmt.size(ctx, cap.total)), style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(6.dp))
                        CapacityBar(cap.total - cap.free, cap.total)
                        Text(stringResource(R.string.space_device_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (cap?.free != null) Text(stringResource(R.string.free_fmt, Fmt.size(ctx, cap.free)), style = MaterialTheme.typography.bodySmall)
                    else Text(stringResource(R.string.space_capacity_unknown), style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                val v = view
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (indexing) {
                        Text(stringResource(R.string.index_running, ids.sumOf { idx[it]?.scanned ?: 0 }), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (v != null) {
                        Text(
                            stringResource(R.string.space_scope, Fmt.number(ctx, v.report.scannedFiles), Fmt.size(ctx, v.report.knownBytes), Fmt.date(ctx, v.createdAt)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (v.report.unknownSizeFiles > 0) Text(stringResource(R.string.space_unknown_sizes, v.report.unknownSizeFiles), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val partial = v.sources.any { s -> idx[s.id]?.complete == false }
                        if (partial) Text(stringResource(R.string.space_partial), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            val v = view ?: return@LazyColumn
            item { SectionTitle(stringResource(R.string.space_largest_folders)) }
            items(v.report.largestFolders.filter { it.path.count { ch -> ch == '/' } > 1 }.take(10), key = { "f" + it.path }) { f ->
                ListItem(
                    headlineContent = { Text(v.label(f.path), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(Fmt.size(ctx, f.bytes) + " · " + pluralStringResource(R.plurals.review_files, f.files, f.files)) },
                    leadingContent = { Icon(Icons.Filled.Folder, null) },
                    modifier = Modifier.clickable { v.folderKeys[f.path]?.let { NodeRef.fromKey(it) }?.let { c.openInBrowser(nav, it, fromSearch = true) } },
                )
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(filter == FileFilter.LARGEST, { filter = FileFilter.LARGEST }, { Text(stringResource(R.string.space_largest_files)) })
                    FilterChip(filter == FileFilter.LARGE, { filter = FileFilter.LARGE }, { Text(stringResource(R.string.space_large, prefs.largeMb)) })
                    FilterChip(filter == FileFilter.OLD_DOWNLOADS, { filter = FileFilter.OLD_DOWNLOADS }, { Text(stringResource(R.string.space_old_downloads, prefs.oldDays)) })
                }
            }
            val files = when (filter) {
                FileFilter.LARGEST -> v.report.largestFiles
                FileFilter.LARGE -> v.report.largeFiles
                FileFilter.OLD_DOWNLOADS -> v.report.oldDownloads
            }
            if (files.isEmpty()) item { Text(stringResource(R.string.space_none), Modifier.padding(horizontal = 16.dp)) }
            items(files, key = { "file-" + it.key }) { f ->
                FileLine(v, f, showDate = filter == FileFilter.OLD_DOWNLOADS) { openFile(f) }
            }
            item {
                SectionTitle(stringResource(R.string.space_duplicates))
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(stringResource(R.string.space_dup_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    if (dupProgress.running) {
                        Text(stringResource(R.string.space_dup_progress, dupProgress.hashed, dupProgress.candidates), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton({ dupJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
                    } else Button({
                        dupJob = scope.launch {
                            val groups = c.spaceTools.duplicates(v)
                            val keys = groups.take(50).flatMap { g -> g.members.map { it.key } }
                            val rows = keys.chunked(500).flatMap { c.db.index().byKeys(it) }
                            view = v.copy(rows = v.rows + rows.associateBy { it.refKey })
                            dups = groups
                        }
                    }, enabled = !indexing) { Text(stringResource(if (dups == null) R.string.space_dup_find else R.string.space_dup_again)) }
                    dups?.let { g ->
                        val total = g.fold(0L) { a, x -> a + x.potentialSavings }
                        Text(
                            if (g.isEmpty()) stringResource(R.string.space_dup_none) else pluralStringResource(R.plurals.space_dup_groups, g.size, g.size, Fmt.size(ctx, total)),
                            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            items(dups.orEmpty().take(50), key = { "d" + it.members.first().key }) { g ->
                val first = v.rows[g.members.first().key]
                ListItem(
                    headlineContent = { Text(first?.originalName ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(stringResource(R.string.space_dup_row, g.members.size, Fmt.size(ctx, g.size), Fmt.size(ctx, g.potentialSavings))) },
                    leadingContent = { Icon(Icons.Filled.ContentCopy, null) },
                    modifier = Modifier.clickable { openGroup = g },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    openGroup?.let { g ->
        val v = view ?: return@let
        val chosen = remember(g) { mutableStateListOf<String>() } // starts empty: nothing is marked for removal
        var working by remember(g) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!working) openGroup = null },
            title = { Text(stringResource(R.string.space_dup_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.space_dup_keep_one), style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(g.members, key = { it.key }) { m ->
                            val r = v.rows[m.key]
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Checkbox(m.key in chosen, { on -> if (on) chosen += m.key else chosen -= m.key }, enabled = !working)
                                Column(Modifier.weight(1f).clickable {
                                    r?.parentKey?.let { NodeRef.fromKey(it) }?.let { p -> openGroup = null; c.openInBrowser(nav, p, m.key, fromSearch = true) }
                                }) {
                                    Text(r?.originalName ?: m.key, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(v.label("/" + (r?.sourceId ?: "") + "/" + (r?.path ?: "")), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    if (chosen.size == g.members.size) Text(stringResource(R.string.space_dup_all_selected), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(enabled = !working && chosen.isNotEmpty() && chosen.size < g.members.size, onClick = {
                    working = true
                    scope.launch {
                        val keep = g.members.first { it.key !in chosen }.key
                        if (!c.spaceTools.stillIdentical(keep, chosen.toList())) {
                            c.ui.message.value = ctx.getString(R.string.space_dup_changed)
                        } else {
                            val entries = chosen.mapNotNull { v.rows[it]?.toEntry() }
                            val left = c.trashEntries(ctx, entries)
                            if (left.isNotEmpty()) c.ui.message.value = ctx.getString(R.string.space_dup_not_recoverable, left.size)
                            dups = dups?.map { d -> if (d === g) d.copy(members = d.members.filter { it.key !in chosen || left.any { e -> e.ref.key() == it.key } }) else d }?.filter { it.members.size > 1 }
                        }
                        working = false
                        openGroup = null
                    }
                }) { Text(stringResource(R.string.to_trash)) }
            },
            dismissButton = { OutlinedButton({ openGroup = null }, enabled = !working) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun FileLine(v: SpaceView, f: ScanFile, showDate: Boolean = false, onClick: () -> Unit) {
    val ctx = LocalContext.current
    ListItem(
        headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                Fmt.size(ctx, f.size) + (if (showDate) " · " + Fmt.shortDate(ctx, f.modified) else "") + " · " + v.label(f.parentPath),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
