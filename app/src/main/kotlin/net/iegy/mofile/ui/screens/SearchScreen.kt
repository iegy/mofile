package net.iegy.mofile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.iegy.mofile.R
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.search.ArabicNormalizer
import net.iegy.mofile.core.search.Chip
import net.iegy.mofile.core.search.ParsedQuery
import net.iegy.mofile.core.search.QueryParser
import net.iegy.mofile.core.search.RelativeDate
import net.iegy.mofile.core.search.SearchCandidate
import net.iegy.mofile.core.search.SearchEngine
import net.iegy.mofile.core.search.SizeOp
import net.iegy.mofile.storage.db.IndexedEntryEntity
import net.iegy.mofile.storage.db.SavedFilterEntity
import net.iegy.mofile.storage.engine.Identity
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.categoryLabel
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.FileRow
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.openEntry
import net.iegy.mofile.ui.openInBrowser

fun IndexedEntryEntity.toEntry(): Entry? {
    val ref = NodeRef.fromKey(refKey) ?: return null
    return Entry(ref, parentKey?.let { NodeRef.fromKey(it) }, originalName, isDir, mime, size, modified, Capabilities())
}

private fun likeEscape(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/** S08: natural-language search over the local index, with editable chips. It never changes files. */
@Composable
fun SearchScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val initial by c.ui.searchText.collectAsState()
    var text by remember { mutableStateOf(initial ?: "") }
    var parsed by remember { mutableStateOf(ParsedQuery.EMPTY) }
    var results by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var pathOf by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var scope0 by remember { mutableStateOf<String?>(null) } // null = all places
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val idx by c.indexer.state.collectAsState()
    val filters by remember { c.db.filters().observe() }.collectAsState(initial = emptyList())
    val fr = remember { FocusRequester() }
    val granted = sources.filter { it.accessState == AccessState.GRANTED }

    LaunchedEffect(Unit) {
        if (initial.isNullOrEmpty()) runCatching { fr.requestFocus() }
        c.ui.searchText.value = null
    }
    val ids = remember(granted, scope0) { Identity.coverage(granted, scope0).map { it.id } }
    val indexCount by remember(ids) { c.db.index().observeCountFor(ids) }.collectAsState(initial = 0)
    LaunchedEffect(ids) { ids.forEach { c.indexer.scanOncePerLaunch(it) } }
    LaunchedEffect(text) { parsed = QueryParser.parse(text) }
    // While a scan runs the count changes every few thousand files; search again only every 20,000, and once at the end.
    val indexing = ids.any { idx[it]?.running == true }
    val indexKey = if (indexing) indexCount / 20_000 else indexCount
    LaunchedEffect(parsed, ids, indexKey, indexing, ids.map { idx[it]?.finishedAt }) {
        busy = false
        if (parsed.isEmpty || ids.isEmpty()) { results = emptyList(); return@LaunchedEffect }
        delay(200)
        busy = true
        val query = parsed
        val found = withContext(Dispatchers.IO) {
            val term = query.chips.filterIsInstance<Chip.Name>().maxByOrNull { it.term.length }?.term
                ?: query.chips.filterIsInstance<Chip.Literal>().firstOrNull()?.phrase?.let { ArabicNormalizer.normalize(it) }
            val ctx = coroutineContext
            val matches = c.db.index().searchCursor(ids, term?.let(::likeEscape)).use { cursor ->
                val candidates = sequence {
                    while (cursor.moveToNext()) {
                        ctx.ensureActive()
                        yield(SearchCandidate(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                            cursor.getString(3), cursor.getString(4), if (cursor.isNull(5)) null else cursor.getLong(5),
                            if (cursor.isNull(6)) null else cursor.getLong(6), cursor.getInt(7) != 0))
                    }
                }
                SearchEngine.search(candidates, query, Instant.now(), ZoneId.systemDefault(), newestFirst = true)
            }
            val byKey = c.db.index().byKeys(matches.map { it.key }).associateBy { it.refKey }
            matches.mapNotNull { r -> byKey[r.key]?.let { row -> row.toEntry()?.let { it to row.path } } }
        }
        results = found.map { it.first }
        pathOf = found.associate { (e, p) -> e.ref.key() to (p.substringBeforeLast('/', "").ifEmpty { "/" }) }
        busy = false
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f).focusRequester(fr), singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.clear)) } },
            )
            if (!parsed.isEmpty) IconButton({
                scope.launch {
                    val now = System.currentTimeMillis()
                    c.db.filters().insert(SavedFilterEntity(name = text.trim(), query = text.trim(), schemaVersion = ParsedQuery.SCHEMA_VERSION, pinned = false, createdAt = now, lastUsed = now))
                    c.ui.message.value = ctx.getString(R.string.filter_saved)
                }
            }) { Icon(Icons.Filled.BookmarkAdd, stringResource(R.string.save_filter)) }
        }
        if (parsed.chips.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            parsed.chips.forEach { chip ->
                InputChip(true, { parsed = parsed.without(chip) }, { Text(chipLabel(chip)) }, trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.remove)) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(scope0 == null, { scope0 = null }, { Text(stringResource(R.string.search_all_places)) })
            granted.forEach { s -> FilterChip(scope0 == s.id, { scope0 = s.id }, { Text(s.label) }) }
        }
        if (parsed.ignoredDestructiveVerb) Text(stringResource(R.string.search_no_actions), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val running = indexing
        Text(
            if (running) stringResource(R.string.index_running, ids.sumOf { idx[it]?.scanned ?: 0 }) else stringResource(R.string.index_coverage, indexCount),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (busy || running) LinearProgressIndicator(Modifier.fillMaxWidth())
        when {
            parsed.isEmpty -> LazyColumn(Modifier.fillMaxSize()) {
                if (filters.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.saved_filters)) }
                    items(filters, key = { it.id }) { f ->
                        ListItem(
                            headlineContent = { Text(f.name) },
                            leadingContent = { Icon(Icons.Filled.Star, null) },
                            trailingContent = { IconButton({ scope.launch { c.db.filters().delete(f.id) } }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) } },
                            modifier = Modifier.clickable { text = f.query; scope.launch { c.db.filters().touch(f.id, System.currentTimeMillis()) } },
                        )
                    }
                }
                item { Text(stringResource(R.string.search_examples), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            results.isEmpty() && !busy -> EmptyState(Icons.Filled.Search, stringResource(R.string.search_none), if (granted.isEmpty()) stringResource(R.string.search_no_places) else null)
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(results.filter { it.ref.sourceId in ids }, key = { it.ref.key() }) { e ->
                    FileRow(
                        e, null, selected = false, compact = false,
                        subtitle = pathOf[e.ref.key()] ?: Fmt.size(ctx, e.size),
                        onClick = { c.openEntry(nav, e) { c.openInBrowser(nav, it.ref, fromSearch = true) } },
                        onLongClick = {},
                        trailing = {
                            e.parent?.let { p -> IconButton({ c.openInBrowser(nav, p, e.ref.key(), fromSearch = true) }) { Icon(Icons.Filled.FolderOpen, stringResource(R.string.open_location)) } }
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun chipLabel(chip: Chip): String {
    val ctx = LocalContext.current
    return when (chip) {
        is Chip.Type -> stringResource(categoryLabel(chip.category))
        is Chip.Size -> stringResource(if (chip.op == SizeOp.GREATER) R.string.chip_size_gt else R.string.chip_size_lt, Fmt.size(ctx, chip.bytes))
        is Chip.Date -> when (chip.kind) {
            RelativeDate.TODAY -> stringResource(R.string.chip_today)
            RelativeDate.YESTERDAY -> stringResource(R.string.chip_yesterday)
            RelativeDate.LAST_N_DAYS -> stringResource(R.string.chip_last_days, chip.days)
            RelativeDate.THIS_WEEK -> stringResource(R.string.chip_this_week)
            RelativeDate.THIS_MONTH -> stringResource(R.string.chip_this_month)
            RelativeDate.OLDER_THAN_N_DAYS -> stringResource(R.string.chip_older_days, chip.days)
        }
        is Chip.Extension -> "\u2066." + chip.ext + "\u2069"
        is Chip.PathHint -> stringResource(R.string.chip_path, chip.hint)
        is Chip.Name -> "“" + chip.term + "”"
        is Chip.Literal -> "“" + chip.phrase + "”"
    }
}
