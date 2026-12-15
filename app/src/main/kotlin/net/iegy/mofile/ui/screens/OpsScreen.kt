package net.iegy.mofile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.storage.db.OperationEntity
import net.iegy.mofile.storage.engine.LiveProgress
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.errorText
import net.iegy.mofile.ui.openInBrowser

private val ATTENTION = setOf(BatchOutcome.PARTIAL.name, BatchOutcome.FAILED.name, BatchOutcome.WAITING_FOR_USER.name, BatchOutcome.INTERRUPTED.name)

/** S07: running, queued, needs attention, done. Cancel, retry failed only, open destination, error details. */
@Composable
fun OpsScreen() {
    val c = LocalC.current
    val ops by remember { c.db.operations().observe() }.collectAsState(initial = emptyList())
    val queued by c.ops.queued.collectAsState()
    val progress by c.engine.progress.collectAsState()
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf<OperationEntity?>(null) }
    val running = ops.filter { it.state == BatchOutcome.RUNNING.name && it.id !in queued }
    val waiting = ops.filter { it.id in queued }
    val attention = ops.filter { it.state in ATTENTION }
    val done = ops.filter { it.state !in ATTENTION && it.state != BatchOutcome.RUNNING.name }

    Column(Modifier.fillMaxSize()) {
        MoTopBar(stringResource(R.string.ops_title), actions = {
            if (done.isNotEmpty() || attention.isNotEmpty()) IconButton({ scope.launch { c.db.operations().clearFinished() } }) {
                Icon(Icons.Filled.ClearAll, stringResource(R.string.ops_clear))
            }
        })
        if (ops.isEmpty()) { EmptyState(Icons.Filled.SwapVert, stringResource(R.string.ops_empty), stringResource(R.string.ops_empty_body)); return@Column }
        LazyColumn(Modifier.fillMaxSize()) {
            section(R.string.ops_running, running, progress) { details = it }
            section(R.string.ops_queued, waiting, progress) { details = it }
            section(R.string.ops_attention, attention, progress) { details = it }
            section(R.string.ops_done, done, progress) { details = it }
        }
    }
    details?.let { op -> OpDetails(op.id) { details = null } }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: Int, list: List<OperationEntity>, progress: Map<String, LiveProgress>, onOpen: (OperationEntity) -> Unit,
) {
    if (list.isEmpty()) return
    item(key = "h$title") { SectionTitle(stringResource(title)) }
    items(list, key = { it.id }) { op -> OpRow(op, progress[op.id]) { onOpen(op) } }
}

@Composable
fun opTitle(op: OperationEntity): String {
    val kind = runCatching { OpKind.valueOf(op.kind) }.getOrNull()
    val label = op.destLabel ?: ""
    return when (kind) {
        OpKind.COPY -> stringResource(R.string.op_copy_to, label)
        OpKind.MOVE -> stringResource(R.string.op_move_to, label)
        OpKind.TRASH -> stringResource(R.string.op_trash)
        OpKind.RESTORE -> stringResource(R.string.op_restore)
        OpKind.DELETE_PERMANENT -> stringResource(R.string.op_delete)
        else -> op.kind
    }
}

@Composable
fun outcomeLabel(state: String): String = stringResource(
    when (state) {
        BatchOutcome.RUNNING.name -> R.string.state_running
        BatchOutcome.DONE.name -> R.string.state_done
        BatchOutcome.PARTIAL.name -> R.string.state_partial
        BatchOutcome.FAILED.name -> R.string.state_failed
        BatchOutcome.CANCELLED.name -> R.string.state_cancelled
        BatchOutcome.WAITING_FOR_USER.name -> R.string.state_waiting
        BatchOutcome.INTERRUPTED.name -> R.string.state_interrupted
        else -> R.string.state_empty
    },
)

@Composable
private fun OpRow(op: OperationEntity, live: LiveProgress?, onClick: () -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(opTitle(op), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        if (live != null) {
            val total = live.totalBytes
            if (total != null && total > 0) LinearProgressIndicator({ (live.bytesDone.toDouble() / total).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.op_progress, live.filesDone, live.totalFiles, Fmt.size(ctx, live.bytesDone), Fmt.size(ctx, total)) +
                    if (live.speed > 0) " · " + Fmt.speed(ctx, live.speed) else "",
                style = MaterialTheme.typography.bodySmall,
            )
            live.currentName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
            Row { TextButton({ c.ops.cancel(op.id) }) { Text(stringResource(R.string.cancel)) } }
        } else {
            Text(
                outcomeLabel(op.state) + " · " + stringResource(R.string.op_counts, op.doneItems, op.totalItems) + " · " + Fmt.date(ctx, op.updatedAt),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (op.state == BatchOutcome.RUNNING.name) Row { TextButton({ c.ops.cancel(op.id) }) { Text(stringResource(R.string.cancel)) } }
        }
    }
}

@Composable
private fun OpDetails(opId: String, onDismiss: () -> Unit) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val op by remember(opId) { c.db.operations().observeOne(opId) }.collectAsState(initial = null)
    val items by remember(opId) { c.db.operations().observeItems(opId) }.collectAsState(initial = emptyList())
    val o = op ?: return
    val top = items.filter { it.parentItemId == null }
    val retryable = o.destKey != null && o.state != BatchOutcome.RUNNING.name && items.any {
        it.state == ItemState.FAILED.name || it.state == ItemState.CANCELLED.name ||
            (it.state == ItemState.QUEUED.name && o.state == BatchOutcome.INTERRUPTED.name)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(opTitle(o)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { Text(outcomeLabel(o.state) + " · " + stringResource(R.string.op_counts, o.doneItems, o.totalItems)) }
                items(top, key = { it.id }) { row ->
                    val st = runCatching { ItemState.valueOf(row.state) }.getOrNull()
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(row.finalName ?: row.srcName, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        val line = when (st) {
                            ItemState.DONE -> stringResource(R.string.item_done)
                            ItemState.SKIPPED -> stringResource(R.string.item_skipped)
                            ItemState.COPIED_SOURCE_REMAINS -> stringResource(R.string.item_copied_source_remains)
                            ItemState.FAILED -> errorText(ctx, row.errorCode?.let { e -> runCatching { ErrorCode.valueOf(e) }.getOrNull() })
                            ItemState.CANCELLED -> stringResource(R.string.state_cancelled)
                            else -> stringResource(R.string.state_running)
                        }
                        Text(line, style = MaterialTheme.typography.bodySmall, color = if (st == ItemState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            Row {
                if (retryable) TextButton({ c.ops.retry(opId); onDismiss() }) { Text(stringResource(R.string.retry_failed)) }
                o.destKey?.let { NodeRef.fromKey(it) }?.let { d -> TextButton({ onDismiss(); c.openInBrowser(nav, d) }) { Text(stringResource(R.string.open_destination)) } }
            }
        },
        dismissButton = { OutlinedButton(onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
