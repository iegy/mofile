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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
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
import net.iegy.mofile.core.search.Chip
import net.iegy.mofile.core.search.ParsedQuery
import net.iegy.mofile.core.search.QueryParser
import net.iegy.mofile.core.search.RelativeDate
import net.iegy.mofile.core.search.SearchCandidate
import net.iegy.mofile.core.search.SearchCollector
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

private const val SEARCH_PAGE = 5000

private fun likeEscape(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/** S08: natural-language search over the local index, with editable chips. It never changes files. */
@Composable
fun SearchScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Saved, so coming back from an opened result finds the same search and not an empty page.
    var text by rememberSaveable { mutableStateOf(c.ui.searchText.value ?: "") }
    var category by rememberSaveable { mutableStateOf(c.ui.searchCategory.value) }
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
    val byId = remember(sources) { sources.associateBy { it.id } }
    val resultsState = rememberLazyListState()

    LaunchedEffect(Unit) {
        if (text.isEmpty() && category == null) runCatching { fr.requestFocus() }
        c.ui.searchText.value = null
        c.ui.searchCategory.value = null
    }
    // A picked folder inside a whole volume is not counted, scanned or listed twice.
    val ids = remember(granted, scope0) { Identity.coverage(granted, scope0).map { it.id } }
    val indexCount by remember(ids) { c.db.index().observeCountFor(ids) }.collectAsState(initial = 0)
    // Look for files that arrived since the last scan (a new photo or download). Does nothing within ten minutes of one.
    LaunchedEffect(ids) { ids.forEach { c.indexer.scan(it) } }
    LaunchedEffect(text, category) { parsed = category?.let { SearchEngine.categoryQuery(it) } ?: QueryParser.parse(text) }
    // While a scan runs the count changes every few thousand files; search again only every 20,000, and once at the end.
    val indexing = ids.any { idx[it]?.running == true }
    val indexKey = if (indexing) indexCount / 20_000 else indexCount
    LaunchedEffect(parsed, ids, indexKey, indexing, ids.map { idx[it]?.finishedAt }) {
        busy = false
        if (parsed.isEmpty || ids.isEmpty()) { results = emptyList(); return@LaunchedEffect }
        delay(200)
        busy = true
        val found = SearchCollector(parsed, Instant.now(), ZoneId.systemDefault())
        val rowOf = HashMap<String, IndexedEntryEntity>() // only what matched, never the whole phone
        suspend fun show() {
            val (list, paths) = withContext(Dispatchers.Default) {
                val rows = found.results().mapNotNull { rowOf[it.key] }
                rows.mapNotNull { it.toEntry() } to rows.associate { it.refKey to it.path.substringBeforeLast('/', "").ifEmpty { "/" } }
            }
            results = list; pathOf = paths
        }
        try {
            run {
                val term = SearchEngine.prefilter(parsed)?.let { likeEscape(it) }
                var after = ""
                var shown = false
                while (true) {
                    val page = c.db.index().page(term, ids, after, SEARCH_PAGE)
                    val hit = withContext(Dispatchers.Default) {
                        page.count { r ->
                            found.add(SearchCandidate(r.refKey, r.originalName, r.searchKey, r.path, r.mime, r.size, r.modified, r.isDir))
                                .also { if (it) rowOf[r.refKey] = r }
                        }
                    }
                    if (page.size < SEARCH_PAGE) break
                    after = page.last().refKey
                    if (!shown && hit > 0 && results.isEmpty()) { shown = true; show() } // something to look at while the rest is read
                }
            }
            show()
        } finally { busy = false }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            OutlinedTextField(
                text, { text = it; category = null }, Modifier.weight(1f).focusRequester(fr), singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) IconButton({ text = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.clear)) } },
            )
            if (text.isNotBlank() && !parsed.isEmpty) IconButton({
                scope.launch {
                    val now = System.currentTimeMillis()
                    c.db.filters().insert(SavedFilterEntity(name = text.trim(), query = text.trim(), schemaVersion = ParsedQuery.SCHEMA_VERSION, pinned = false, createdAt = now, lastUsed = now))
                    c.ui.message.value = ctx.getString(R.string.filter_saved)
                }
            }) { Icon(Icons.Filled.BookmarkAdd, stringResource(R.string.save_filter)) }
        }
        if (parsed.chips.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            parsed.chips.forEach { chip ->
                InputChip(true, { if (category != null) category = null else parsed = parsed.without(chip) }, { Text(chipLabel(chip)) }, trailingIcon = { Icon(Icons.Filled.Close, stringResource(R.string.remove)) })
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
            else -> LazyColumn(Modifier.fillMaxSize(), state = resultsState) {
                item(key = "count") {
                    Text(pluralStringResource(R.plurals.search_results_n, results.size, Fmt.number(ctx, results.size)), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(results, key = { it.ref.key() }) { e ->
                    FileRow(
                        e, c.actions.imageModelSync(byId[e.ref.sourceId], e), selected = false, compact = false,
                        subtitle = pathOf[e.ref.key()] ?: Fmt.size(ctx, e.size),
                        onClick = { c.openEntry(nav, e, results) { c.openInBrowser(nav, it.ref, fromSearch = true) } },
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
