package net.iegy.mofile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.storage.db.TrashRecordEntity
import net.iegy.mofile.storage.engine.RestoreOutcome
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.DestRequest
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.errorText
import net.iegy.mofile.ui.foldersChanged

/** S10: MoFile's own recoverable trash. Restore goes back to the original folder, or asks where if that is gone. */
@Composable
fun TrashScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by remember { c.db.trash().observe() }.collectAsState(initial = emptyList())
    var confirmDelete by remember { mutableStateOf<TrashRecordEntity?>(null) }
    var emptyIds by remember { mutableStateOf<List<String>?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { runCatching { c.trash.reconcile() } }

    fun purge(ids: List<String>) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val deleted = c.trash.deleteForever(ids)
                c.ui.message.value = if (deleted == ids.size) ctx.resources.getQuantityString(R.plurals.deleted_n, deleted, deleted)
                else ctx.getString(R.string.delete_partial, deleted, ids.size - deleted)
            } finally {
                busy = false
            }
        }
    }

    fun restore(r: TrashRecordEntity) = scope.launch {
        busy = true
        val res = c.trash.restore(r.id)
        busy = false
        when (res.outcome) {
            RestoreOutcome.RESTORED -> {
                c.ui.message.value = ctx.getString(R.string.restored_as, res.finalName ?: r.originalName)
                net.iegy.mofile.core.model.NodeRef.fromKey(r.originalParentKey)?.let { c.foldersChanged(listOf(it)) }
            }
            RestoreOutcome.NEEDS_DESTINATION, RestoreOutcome.DESTINATION_OTHER_SOURCE -> {
                c.ui.message.value = ctx.getString(R.string.trash_pick_folder)
                c.ui.dest.value = DestRequest(DestMode.RESTORE, trashRecordId = r.id)
                nav.navigate(Routes.DEST)
            }
            RestoreOutcome.MISSING -> c.ui.message.value = ctx.getString(R.string.trash_missing)
            RestoreOutcome.FAILED -> c.ui.message.value = errorText(ctx, res.code)
        }
    }

    Scaffold(topBar = {
        MoTopBar(stringResource(R.string.trash_title), actions = {
            if (records.isNotEmpty()) IconButton({ emptyIds = records.map { it.id } }, enabled = !busy) { Icon(Icons.Filled.DeleteSweep, stringResource(R.string.trash_empty_all)) }
        })
    }) { pad ->
        if (records.isEmpty()) {
            Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.RestoreFromTrash, stringResource(R.string.trash_empty), stringResource(R.string.trash_empty_body)) }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(stringResource(R.string.trash_note), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(records, key = { it.id }) { r ->
                ListItem(
                    headlineContent = { Text(r.originalName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(stringResource(R.string.trash_from, r.originalParentLabel.ifEmpty { "/" }), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.trash_when, Fmt.date(ctx, r.trashedAt)) + " · " +
                                    (r.expiresAt?.let { stringResource(R.string.trash_expires, Fmt.shortDate(ctx, it)) } ?: stringResource(R.string.trash_no_expiry)) +
                                    (if (!r.isDir) " · " + Fmt.size(ctx, r.size) else ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    leadingContent = { Icon(if (r.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                    trailingContent = {
                        Row {
                            IconButton({ restore(r) }, enabled = !busy) { Icon(Icons.Filled.RestoreFromTrash, stringResource(R.string.restore)) }
                            IconButton({ confirmDelete = r }, enabled = !busy) { Icon(Icons.Filled.DeleteForever, stringResource(R.string.delete_permanently), tint = MaterialTheme.colorScheme.error) }
                        }
                    },
                )
            }
        }
    }

    confirmDelete?.let { r ->
        ConfirmDialog(
            stringResource(R.string.trash_delete_title), stringResource(R.string.trash_delete_body, r.originalName),
            stringResource(R.string.delete_permanently), danger = true, onDismiss = { confirmDelete = null },
        ) {
            confirmDelete = null
            purge(listOf(r.id))
        }
    }
    emptyIds?.let { ids ->
        val n = ids.size
        ConfirmDialog(
            stringResource(R.string.trash_empty_all), pluralStringResource(R.plurals.trash_empty_body, n, n),
            stringResource(R.string.delete_permanently), danger = true, onDismiss = { emptyIds = null },
        ) {
            emptyIds = null
            purge(ids)
        }
    }
}
