package net.iegy.mofile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.rename.RenamePattern
import net.iegy.mofile.core.rename.RenamePlan
import net.iegy.mofile.core.rename.RenameStatus
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar

private enum class Mode { SEQUENCE, DATE, REPLACE }

/** S11: batch rename. Shows every before → after, counts changes and conflicts, and runs only a clean plan. */
@Composable
fun RenameScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember { c.ui.toolRefs.value }
    var mode by remember { mutableStateOf(Mode.SEQUENCE) }
    var prefix by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("1") }
    var digits by remember { mutableStateOf("3") }
    var datePattern by remember { mutableStateOf("yyyy-MM-dd") }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var keepExt by remember { mutableStateOf(true) }
    var plan by remember { mutableStateOf<RenamePlan?>(null) }
    var notSameFolder by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }

    val pattern: RenamePattern? = when (mode) {
        Mode.SEQUENCE -> RenamePattern.Sequence(prefix, start.toIntOrNull()?.coerceAtLeast(0) ?: 1, digits.toIntOrNull()?.coerceIn(1, 8) ?: 3)
        Mode.DATE -> runCatching { java.time.format.DateTimeFormatter.ofPattern(datePattern); RenamePattern.DateCounter(datePattern, 2) }.getOrNull()
        Mode.REPLACE -> if (find.isEmpty()) null else RenamePattern.FindReplace(find, replace, caseSensitive)
    }

    LaunchedEffect(pattern, keepExt) {
        if (pattern == null || entries.isEmpty()) { plan = null; return@LaunchedEffect }
        delay(150)
        val p = c.renameTools.plan(entries, pattern, keepExt)
        notSameFolder = p == null
        plan = p
    }

    Scaffold(
        topBar = { MoTopBar(stringResource(R.string.batch_rename)) },
        bottomBar = {
            BottomAppBar {
                val p = plan
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (p != null) {
                        Text(pluralStringResource(R.plurals.rename_changes, p.changed, p.changed), style = MaterialTheme.typography.bodyMedium)
                        if (p.problems > 0) Text(pluralStringResource(R.plurals.rename_problems, p.problems, p.problems), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton({ nav.popBackStack() }, enabled = !running) { Text(stringResource(R.string.cancel)) }
                Button(enabled = !running && p0(plan), onClick = {
                    val p = plan ?: return@Button
                    running = true
                    scope.launch {
                        val r = c.renameTools.execute(p)
                        entries.mapNotNull { it.parent }.distinct().forEach { runCatching { c.indexer.refreshFolder(it) } }
                        c.ui.message.value = when {
                            r.rolledBack -> ctx.getString(R.string.rename_rolled_back)
                            r.failed > 0 -> ctx.getString(R.string.rename_partial, r.renamed, r.failed)
                            else -> ctx.resources.getQuantityString(R.plurals.rename_done, r.renamed, r.renamed)
                        }
                        running = false
                        nav.popBackStack()
                    }
                }) { Text(stringResource(R.string.rename)) }
            }
        },
    ) { pad ->
        if (entries.isEmpty()) {
            Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.DriveFileRenameOutline, stringResource(R.string.rename_nothing)) }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(mode == Mode.SEQUENCE, { mode = Mode.SEQUENCE }, { Text(stringResource(R.string.rename_sequence)) })
                        FilterChip(mode == Mode.DATE, { mode = Mode.DATE }, { Text(stringResource(R.string.rename_date)) })
                        FilterChip(mode == Mode.REPLACE, { mode = Mode.REPLACE }, { Text(stringResource(R.string.rename_replace)) })
                    }
                    when (mode) {
                        Mode.SEQUENCE -> {
                            OutlinedTextField(prefix, { prefix = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rename_prefix)) }, singleLine = true)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(start, { start = it.filter(Char::isDigit).take(6) }, Modifier.weight(1f), label = { Text(stringResource(R.string.rename_start)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                                OutlinedTextField(digits, { digits = it.filter(Char::isDigit).take(1) }, Modifier.weight(1f), label = { Text(stringResource(R.string.rename_digits)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            }
                        }
                        Mode.DATE -> {
                            OutlinedTextField(datePattern, { datePattern = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rename_date_pattern)) }, singleLine = true, isError = pattern == null)
                            Text(stringResource(R.string.rename_date_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Mode.REPLACE -> {
                            OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rename_find)) }, singleLine = true)
                            OutlinedTextField(replace, { replace = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rename_with)) }, singleLine = true)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.rename_case), Modifier.weight(1f))
                                Switch(caseSensitive, { caseSensitive = it })
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.rename_keep_ext), Modifier.weight(1f))
                        Switch(keepExt, { keepExt = it })
                    }
                    if (notSameFolder) Text(stringResource(R.string.rename_same_folder), color = MaterialTheme.colorScheme.error)
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            items(plan?.items.orEmpty(), key = { it.key }) { item ->
                val bad = item.status != RenameStatus.OK && item.status != RenameStatus.UNCHANGED
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.oldName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyMedium)
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.padding(horizontal = 6.dp))
                        Text(
                            item.newName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                            color = if (bad) MaterialTheme.colorScheme.error else if (item.status == RenameStatus.UNCHANGED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (bad) Text(statusLabel(item.status, item.reason), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun p0(plan: RenamePlan?) = plan != null && plan.executable && plan.changed > 0

@Composable
private fun statusLabel(s: RenameStatus, reason: String?): String = when (s) {
    RenameStatus.INVALID -> net.iegy.mofile.ui.nameError(LocalContext.current, reason) ?: stringResource(R.string.name_forbidden)
    RenameStatus.DUPLICATE_TARGET -> stringResource(R.string.rename_dup_target)
    RenameStatus.EXISTS_OUTSIDE_BATCH -> stringResource(R.string.rename_exists)
    else -> ""
}
