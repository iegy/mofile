package net.iegy.mofile.ui.screens

import android.os.StatFs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.iegy.mofile.R
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.categoryIcon
import net.iegy.mofile.ui.categoryLabel
import net.iegy.mofile.ui.components.CapacityBar
import net.iegy.mofile.ui.components.FileRow
import net.iegy.mofile.ui.components.OpsAction
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.rememberFolderPicker
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry

data class Capacity(val total: Long?, val free: Long?)

/** Capacity only when the system reports it; SAF trees usually report free space only. */
suspend fun capacityOf(c: net.iegy.mofile.AppContainer, s: Source): Capacity = withContext(Dispatchers.IO) {
    if (s.accessState != AccessState.GRANTED) return@withContext Capacity(null, null)
    if (s.kind == SourceKind.LOCAL_FS) runCatching { StatFs(s.grant).let { Capacity(it.totalBytes, it.availableBytes) } }.getOrDefault(Capacity(null, null))
    else Capacity(null, runCatching { c.sources.backend(s).freeSpace(s.rootRef) }.getOrNull())
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val prefs by c.settings.prefs.collectAsState()
    val pick = rememberFolderPicker()
    val recent by remember(sources) {
        c.db.index().observeRecent(sources.filter { it.accessState == AccessState.GRANTED }.map { it.id }, 8)
    }.collectAsState(initial = emptyList())
    var caps by remember { mutableStateOf<Map<String, Capacity>>(emptyMap()) }
    LaunchedEffect(sources) { caps = sources.associate { it.id to capacityOf(c, it) } }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.app_name)) },
            navigationIcon = { Icon(painterResource(R.drawable.mofile_logo), null, Modifier.padding(start = 12.dp).width(32.dp), tint = androidx.compose.ui.graphics.Color.Unspecified) },
            actions = {
                OpsAction()
                IconButton({ nav.navigate(Routes.SETTINGS) }) { Icon(Icons.Filled.Settings, stringResource(R.string.settings_title)) }
            },
        )
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp).clickable { c.ui.searchText.value = ""; nav.navigate(Routes.SEARCH) },
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.home_places)) }
            if (sources.isEmpty()) item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.home_no_places)) },
                    supportingContent = { Text(stringResource(R.string.home_no_places_body)) },
                    leadingContent = { Icon(Icons.Filled.Add, null) },
                    modifier = Modifier.clickable(onClick = pick),
                )
            }
            items(sources, key = { it.id }) { s ->
                val cap = caps[s.id]
                ListItem(
                    headlineContent = { Text(s.label) },
                    supportingContent = {
                        Column {
                            when {
                                s.accessState != AccessState.GRANTED -> Text(stringResource(R.string.place_needs_relink), color = MaterialTheme.colorScheme.error)
                                cap?.total != null && cap.free != null -> {
                                    Text(stringResource(R.string.capacity_fmt, Fmt.size(ctx, cap.free), Fmt.size(ctx, cap.total)))
                                    CapacityBar(cap.total - cap.free, cap.total)
                                }
                                cap?.free != null -> Text(stringResource(R.string.free_fmt, Fmt.size(ctx, cap.free)))
                                else -> Text(stringResource(if (s.kind == SourceKind.SAF_TREE) R.string.place_folder else R.string.place_storage))
                            }
                        }
                    },
                    leadingContent = { Icon(if (s.accessState == AccessState.GRANTED) Icons.Filled.SdStorage else Icons.Filled.Warning, null) },
                    modifier = Modifier.clickable {
                        if (s.accessState == AccessState.GRANTED) c.openInBrowser(nav, s.rootRef) else nav.navigate(Routes.SOURCES)
                    },
                )
            }
            if (sources.isNotEmpty()) item { TextButton(pick, Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.add_folder)) } }
            item { SectionTitle(stringResource(R.string.home_categories)) }
            item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val cats = listOf(Category.IMAGE to "images", Category.VIDEO to "videos", Category.AUDIO to "audio", Category.DOCUMENT to "documents", Category.ARCHIVE to "archives", Category.APK to "apk")
                    cats.forEach { (cat, q) ->
                        AssistChip({ c.ui.searchText.value = q; nav.navigate(Routes.SEARCH) }, { Text(stringResource(categoryLabel(cat))) }, leadingIcon = { Icon(categoryIcon(cat), null) })
                    }
                    AssistChip({ c.ui.searchText.value = "downloads"; nav.navigate(Routes.SEARCH) }, { Text(stringResource(R.string.cat_downloads)) }, leadingIcon = { Icon(Icons.Filled.Download, null) })
                }
            }
            item { SectionTitle(stringResource(R.string.home_tools)) }
            item {
                ListItem(headlineContent = { Text(stringResource(R.string.trash_title)) }, supportingContent = { Text(stringResource(R.string.trash_home_desc)) }, leadingContent = { Icon(Icons.Filled.Delete, null) }, modifier = Modifier.clickable { nav.navigate(Routes.TRASH) })
                ListItem(headlineContent = { Text(stringResource(R.string.tools_title)) }, supportingContent = { Text(stringResource(R.string.tools_home_desc)) }, leadingContent = { Icon(Icons.Filled.Build, null) }, modifier = Modifier.clickable { c.ui.message.value = ctx.getString(R.string.tools_hint) })
            }
            if (prefs.showRecent && recent.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.home_recent)) }
                items(recent, key = { it.refKey }) { r ->
                    val ref = NodeRef.fromKey(r.refKey) ?: return@items
                    val e = Entry(ref, r.parentKey?.let { NodeRef.fromKey(it) }, r.originalName, r.isDir, r.mime, r.size, r.modified, Capabilities())
                    FileRow(e, null, selected = false, compact = true, subtitle = r.path, onClick = {
                        val parent = e.parent
                        if (parent != null) c.openInBrowser(nav, parent, r.refKey)
                    }, onLongClick = {})
                }
            }
        }
    }
}
