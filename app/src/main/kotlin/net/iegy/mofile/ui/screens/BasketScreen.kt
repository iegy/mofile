package net.iegy.mofile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.storage.db.BasketItemEntity
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.DestRequest
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.NameDialog
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.openEntry
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.shareEntries
import net.iegy.mofile.ui.sendToJisr
import net.iegy.mofile.ui.trashEntries

fun BasketItemEntity.toEntry(): Entry? = NodeRef.fromKey(refKey)?.let { Entry(it, null, name, isDir, mime, size, modified, Capabilities()) }

/** Basket: references gathered from several folders, acted on together. It never copies or reserves space. */
@Composable
fun BasketScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by c.basket.items.collectAsState(initial = emptyList())
    val collections by c.basket.collections.collectAsState(initial = emptyList())
    var nested by remember { mutableStateOf<Set<String>>(emptySet()) }
    var saving by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { c.basket.revalidate() }
    LaunchedEffect(items.map { it.refKey }) { nested = c.basket.nestedKeys(items.map { it.refKey }) }

    fun go(mode: DestMode) = scope.launch {
        val refs = c.basket.executable()
        if (refs.isEmpty()) { c.ui.message.value = ctx.getString(R.string.basket_nothing_ready); return@launch }
        c.ui.dest.value = DestRequest(mode, refs, fromBasket = true)
        nav.navigate(Routes.DEST)
    }

    Scaffold(
        topBar = {
            MoTopBar(stringResource(R.string.basket_title), actions = {
                if (items.isNotEmpty()) {
                    IconButton({ saving = true }) { Icon(Icons.Filled.Save, stringResource(R.string.basket_save)) }
                    IconButton({ confirmClear = true }) { Icon(Icons.Filled.Close, stringResource(R.string.basket_clear)) }
                }
            })
        },
        bottomBar = {
            if (items.isNotEmpty()) BottomAppBar {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    BarAction(Icons.Filled.ContentCopy, R.string.copy) { go(DestMode.COPY) }
                    BarAction(Icons.AutoMirrored.Filled.DriveFileMove, R.string.move) { go(DestMode.MOVE) }
                    BarAction(Icons.Filled.Share, R.string.share) { scope.launch { c.shareEntries(ctx, items.filter { it.state == "OK" }.mapNotNull { it.toEntry() }) } }
                    BarAction(Icons.AutoMirrored.Filled.Send, R.string.send_jisr_short) { scope.launch { c.sendToJisr(ctx, items.filter { it.state == "OK" }.mapNotNull { it.toEntry() }) } }
                    BarAction(Icons.Filled.Delete, R.string.to_trash) { confirmTrash = true }
                }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            if (items.isEmpty()) item { EmptyState(Icons.Filled.ShoppingBasket, stringResource(R.string.basket_empty), stringResource(R.string.basket_empty_body)) }
            else item {
                Text(
                    stringResource(R.string.basket_note) + if (nested.isNotEmpty()) "\n" + stringResource(R.string.basket_nested_note) else "",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(items, key = { it.id }) { it0 ->
                val e = it0.toEntry()
                ListItem(
                    headlineContent = { Text(it0.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val parts = buildList {
                            if (!it0.isDir) add(Fmt.size(ctx, it0.size))
                            when (it0.state) {
                                "MISSING" -> add(stringResource(R.string.basket_missing))
                                "UNAVAILABLE" -> add(stringResource(R.string.basket_unavailable))
                                "CHANGED" -> add(stringResource(R.string.basket_changed))
                            }
                            if (it0.refKey in nested) add(stringResource(R.string.basket_inside_folder))
                        }
                        Text(parts.joinToString(" · "), color = if (it0.state == "MISSING" || it0.state == "UNAVAILABLE") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    leadingContent = { Icon(if (it0.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                    trailingContent = { IconButton({ scope.launch { c.basket.remove(listOf(it0.refKey)) } }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) } },
                    modifier = Modifier.clickable(enabled = e != null && it0.state != "MISSING" && it0.state != "UNAVAILABLE") {
                        e?.let { x -> c.openEntry(nav, x) { d -> c.openInBrowser(nav, d.ref) } }
                    },
                )
            }
            if (collections.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.basket_collections)) }
                items(collections, key = { "c" + it.id }) { col ->
                    ListItem(
                        headlineContent = { Text(col.name) },
                        supportingContent = { Text(Fmt.date(ctx, col.createdAt)) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ scope.launch { c.basket.loadCollection(col.id) } }) { Text(stringResource(R.string.basket_load)) }
                                IconButton({ scope.launch { c.basket.deleteCollection(col.id) } }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
                            }
                        },
                    )
                }
            }
        }
    }

    if (saving) NameDialog(
        stringResource(R.string.basket_save), "", stringResource(R.string.save), selectBaseName = false,
        validate = { n -> if (n.isBlank()) ctx.getString(R.string.name_empty) else null },
        onDismiss = { saving = false },
    ) { n -> saving = false; scope.launch { c.basket.saveAsCollection(n.trim()); c.ui.message.value = ctx.getString(R.string.basket_saved) } }
    if (confirmClear) ConfirmDialog(
        stringResource(R.string.basket_clear), stringResource(R.string.basket_clear_body), stringResource(R.string.basket_clear), onDismiss = { confirmClear = false },
    ) { confirmClear = false; scope.launch { c.basket.clear() } }
    if (confirmTrash) {
        val n = items.size
        ConfirmDialog(
            pluralStringResource(R.plurals.basket_trash_title, n, n), stringResource(R.string.basket_trash_body), stringResource(R.string.to_trash), onDismiss = { confirmTrash = false },
        ) {
            confirmTrash = false
            scope.launch {
                val refs = c.basket.executable().map { it.key() }.toSet()
                val entries = items.filter { it.refKey in refs }.mapNotNull { it.toEntry() }
                val left = c.trashEntries(ctx, entries)
                c.basket.remove(entries.map { it.ref.key() }.filter { k -> left.none { it.ref.key() == k } })
                if (left.isNotEmpty()) c.ui.message.value = ctx.getString(R.string.space_dup_not_recoverable, left.size)
            }
        }
    }
}

@Composable
fun BarAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null)
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall)
    }
}
