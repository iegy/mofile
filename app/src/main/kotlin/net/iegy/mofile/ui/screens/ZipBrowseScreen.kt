package net.iegy.mofile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.storage.engine.ZipListing
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.DestRequest
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.PasswordDialog

/** Archive view: lists entries without extracting; unsafe paths are shown and never written. */
@Composable
fun ZipBrowseScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val zip = c.ui.zip.collectAsState().value
    var listing by remember(zip) { mutableStateOf<ZipListing?>(null) }
    val chosen = remember(zip) { mutableStateListOf<String>() }

    val password by c.ui.zipPassword.collectAsState()
    val wrong by c.ui.zipPasswordWrong.collectAsState()
    var ask by remember(zip) { mutableStateOf(false) }
    LaunchedEffect(zip, password) {
        if (zip == null) return@LaunchedEffect
        val l = c.archiveTools.list(zip, password)
        listing = l
        if (l.locked && password != null) { c.ui.zipPassword.value = null; c.ui.zipPasswordWrong.value = true }
        if (l.locked) ask = true
    }
    LaunchedEffect(wrong) { if (wrong) ask = true }

    fun extract(selected: List<String>) {
        val z = zip ?: return
        if (listing?.locked == true) { ask = true; return }
        c.ui.dest.value = DestRequest(DestMode.EXTRACT, zipSource = z, zipEntries = selected)
        nav.navigate(Routes.DEST)
    }

    Scaffold(
        topBar = {
            MoTopBar(zip?.name ?: "", actions = {
                val l = listing
                if (l != null && l.items.isNotEmpty()) IconButton({
                    val all = l.items.filter { !it.isDir && it.rejected == null }.map { it.path }.distinct()
                    if (chosen.size == all.size) chosen.clear() else { chosen.clear(); chosen.addAll(all) }
                }) { Icon(Icons.Filled.SelectAll, stringResource(R.string.select_all)) }
            })
        },
        bottomBar = {
            val l = listing
            if (l != null && !l.unsupported && l.items.isNotEmpty()) BottomAppBar {
                Text(
                    if (chosen.isEmpty()) stringResource(R.string.zip_extract_all_hint) else pluralStringResource(R.plurals.selected_n, chosen.size, chosen.size),
                    Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                Button({ extract(chosen.toList()) }) { Text(stringResource(if (chosen.isEmpty()) R.string.zip_extract_all else R.string.zip_extract_selected)) }
            }
        },
    ) { pad ->
        val l = listing
        when {
            zip == null -> Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.Archive, stringResource(R.string.err_not_found)) }
            l == null -> LinearProgressIndicator(Modifier.padding(pad).padding(16.dp))
            l.locked && l.items.isEmpty() -> Column(Modifier.padding(pad)) {
                EmptyState(Icons.Filled.Lock, stringResource(R.string.archive_locked)) { Button({ ask = true }) { Text(stringResource(R.string.archive_enter_password)) } }
            }
            l.unsupported -> Column(Modifier.padding(pad)) {
                EmptyState(Icons.Filled.Warning, stringResource(R.string.zip_unsupported), stringResource(when (l.code) {
                    ErrorCode.PART_MISSING -> R.string.err_part_missing
                    ErrorCode.TOO_LARGE -> R.string.archive_needs_memory
                    else -> R.string.zip_unsupported_body
                }))
            }
            else -> LazyColumn(Modifier.fillMaxSize().padding(pad)) {
                item {
                    val files = l.items.count { !it.isDir }
                    val total = l.items.fold(0L) { a, x -> a + (x.size ?: 0) }
                    Text(
                        pluralStringResource(R.plurals.review_files, files, files) + " · " + Fmt.size(ctx, total) +
                            (if (l.truncated) "\n" + stringResource(R.string.zip_truncated) else ""),
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                itemsIndexed(l.items, key = { i, _ -> i }) { _, item ->
                    val ok = item.rejected == null && !item.isDir
                    ListItem(
                        headlineContent = { Text(item.path, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                        supportingContent = {
                            if (item.rejected != null) Text(stringResource(R.string.zip_rejected), color = MaterialTheme.colorScheme.error)
                            else if (!item.isDir) Text(Fmt.size(ctx, item.size))
                        },
                        leadingContent = { Icon(if (item.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                        trailingContent = { if (ok) Checkbox(item.path in chosen, { on -> if (on) chosen += item.path else chosen -= item.path }) },
                        modifier = Modifier.clickable(enabled = ok) { if (item.path in chosen) chosen -= item.path else chosen += item.path },
                    )
                }
            }
        }
    }
    if (ask) PasswordDialog(stringResource(R.string.archive_locked), if (wrong) stringResource(R.string.err_password) else null, onDismiss = { ask = false }) {
        ask = false
        c.ui.zipPasswordWrong.value = false
        c.ui.zipPassword.value = it
    }
}
