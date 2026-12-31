package net.iegy.mofile.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.FileRow
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.openEntry
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.sendToJisr
import net.iegy.mofile.ui.trashEntries

private val THRESHOLDS_MB = listOf(50, 100, 500, 1000)

/** Biggest files across the allowed places, from the local index, with selection and quick move to trash. */
@Composable
fun LargeFilesScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val idx by c.indexer.state.collectAsState()
    val granted = remember(sources) { Identity.coverage(sources) }
    val ids = remember(granted) { granted.map { it.id } }
    val byId = remember(sources) { sources.associateBy { it.id } }
    var minMb by remember { mutableStateOf(100) }
    var files by remember(ids, minMb) { mutableStateOf<List<Entry>?>(null) }
    var selected by remember(ids, minMb) { mutableStateOf<Set<String>>(emptySet()) }
    var pending by remember { mutableStateOf<List<Entry>?>(null) }
    var moving by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableStateOf(0) }
    val scanning = ids.any { idx[it]?.running == true }

    LaunchedEffect(ids, minMb) { pending = null }
    LaunchedEffect(ids) { ids.forEach { c.indexer.scanOncePerLaunch(it) } }
    LaunchedEffect(ids, minMb, reloadTick, scanning, ids.map { idx[it]?.finishedAt }) {
        files = c.home.largest(ids, minMb * 1_000_000L).mapNotNull { it.toEntry() }
        selected = selected.filter { k -> files!!.any { it.ref.key() == k } }.toSet()
    }
    val chosen = files.orEmpty().filter { it.ref.key() in selected }
    val chosenBytes = chosen.sumOf { it.size ?: 0L }

    Scaffold(
        topBar = {
            MoTopBar(stringResource(R.string.sc_large), actions = {
                val all = files.orEmpty()
                if (all.isNotEmpty()) IconButton({ selected = if (selected.size == all.size) emptySet() else all.map { it.ref.key() }.toSet() }) {
                    Icon(Icons.Filled.DoneAll, stringResource(R.string.select_all))
                }
            })
        },
        bottomBar = {
            AnimatedVisibility(chosen.isNotEmpty(), enter = expandVertically(), exit = shrinkVertically()) {
                BottomAppBar {
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(pluralStringResource(R.plurals.selected_n, chosen.size, chosen.size), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.large_frees_fmt, Fmt.size(ctx, chosenBytes)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ scope.launch { c.sendToJisr(ctx, chosen) } }) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send_jisr))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button({ pending = chosen }, enabled = !moving && chosen.isNotEmpty(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                        Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.to_trash))
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(THRESHOLDS_MB) { mb ->
                    FilterChip(minMb == mb, { minMb = mb }, { Text(stringResource(R.string.large_over_fmt, Fmt.size(ctx, mb * 1_000_000L))) })
                }
            }
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            val list = files
            when {
                list == null -> {}
                list.isEmpty() -> EmptyState(Icons.Outlined.Straighten, stringResource(R.string.large_none), stringResource(R.string.large_none_body))
                else -> {
                    Text(
                        stringResource(R.string.large_summary_fmt, Fmt.number(ctx, list.size), Fmt.size(ctx, list.sumOf { it.size ?: 0L })),
                        Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(list, key = { it.ref.key() }) { e ->
                            val k = e.ref.key()
                            val on = k in selected
                            FileRow(
                                e, c.actions.imageModelSync(byId[e.ref.sourceId], e), selected = on, compact = false,
                                subtitle = Fmt.size(ctx, e.size) + " · " + Fmt.shortDate(ctx, e.modified),
                                onClick = { if (selected.isNotEmpty()) selected = if (on) selected - k else selected + k else c.openEntry(nav, e, list) { d -> c.openInBrowser(nav, d.ref) } },
                                onLongClick = { selected = if (on) selected - k else selected + k },
                                trailing = { Checkbox(on, { selected = if (it) selected + k else selected - k }) },
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }

    pending?.let { list ->
        ConfirmDialog(
            stringResource(R.string.large_trash_title),
            pluralStringResource(R.plurals.large_trash_body, list.size, list.size, Fmt.size(ctx, list.sumOf { it.size ?: 0L })),
            stringResource(R.string.to_trash), danger = false, onDismiss = { pending = null },
        ) {
            pending = null
            if (moving) return@ConfirmDialog
            moving = true
            c.scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                try {
                    val left = c.trashEntries(ctx, list)
                    if (left.isNotEmpty()) c.ui.message.value = ctx.getString(R.string.space_dup_not_recoverable, left.size)
                } finally {
                    selected = emptySet()
                    moving = false
                    reloadTick++
                }
            }
        }
    }
}
