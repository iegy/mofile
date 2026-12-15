package net.iegy.mofile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.data.EditLoad
import net.iegy.mofile.data.SaveOutcome
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar

/** Small UTF-8 text editor. Only text that loaded cleanly is editable, so a save can never damage a binary file. */
@Composable
fun EditorScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val e = c.ui.editor.collectAsState().value
    if (e == null) {
        Scaffold(topBar = { MoTopBar("") }) { pad -> Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.Description, stringResource(R.string.err_not_found)) } }
        return
    }
    var load by remember(e) { mutableStateOf<EditLoad?>(null) }
    var value by remember(e) { mutableStateOf(TextFieldValue("")) }
    var saved by remember(e) { mutableStateOf("") }
    var bom by remember(e) { mutableStateOf(false) }
    var openedModified by remember(e) { mutableStateOf<Long?>(null) }
    var saving by remember(e) { mutableStateOf(false) }
    var askLeave by remember { mutableStateOf(false) }
    var askOverwrite by remember { mutableStateOf(false) }
    val dirty = load is EditLoad.Ok && value.text != saved

    LaunchedEffect(e) {
        val r = c.actions.loadForEdit(e.ref)
        if (r is EditLoad.Ok) {
            value = TextFieldValue(r.text); saved = r.text; bom = r.bom; openedModified = r.modified
        }
        load = r
    }

    fun save(force: Boolean, then: () -> Unit = {}) {
        if (saving) return
        saving = true
        scope.launch {
            val text = value.text
            val r = c.actions.saveText(e.ref, text, bom, openedModified, force, saved)
            saving = false
            when (r) {
                SaveOutcome.SAVED -> {
                    saved = text
                    openedModified = c.actions.modifiedOf(e.ref)
                    (c.actions.stat(e.ref) as? StorageResult.Ok)?.value?.let { fresh ->
                        if (c.ui.viewer.value?.ref == e.ref) c.ui.viewer.value = fresh
                    }
                    e.parent?.let { p -> c.scope.launch { runCatching { c.indexer.refreshFolder(p) } }; c.ui.folderChanged(p) }
                    c.ui.message.value = ctx.getString(R.string.editor_saved)
                    then()
                }
                SaveOutcome.CHANGED -> askOverwrite = true
                SaveOutcome.FAILED -> c.ui.message.value = ctx.getString(R.string.editor_save_failed)
            }
        }
    }

    BackHandler(enabled = dirty) { askLeave = true }

    Scaffold(topBar = {
        MoTopBar(e.name, onBack = { if (dirty) askLeave = true else nav.popBackStack() }, actions = {
            if (saving) CircularProgressIndicator(Modifier.padding(12.dp).then(Modifier), strokeWidth = 2.dp)
            else IconButton({ save(false) }, enabled = dirty, modifier = Modifier.testTag("editor_save")) {
                Icon(Icons.Filled.Save, stringResource(R.string.save))
            }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            when (val l = load) {
                null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                EditLoad.TooBig -> EmptyState(Icons.Filled.Description, stringResource(R.string.editor_too_big), stringResource(R.string.editor_too_big_body, Fmt.size(ctx, net.iegy.mofile.data.EDIT_MAX_BYTES.toLong())))
                EditLoad.NotText -> EmptyState(Icons.Filled.Description, stringResource(R.string.editor_not_text), stringResource(R.string.editor_not_text_body))
                EditLoad.Failed -> EmptyState(Icons.Filled.Description, stringResource(R.string.viewer_cant_read))
                is EditLoad.Ok -> {
                    Surface(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        BasicTextField(
                            value, { value = it },
                            Modifier.fillMaxSize().padding(14.dp).testTag("editor_field"),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        )
                    }
                    val lines = value.text.count { it == '\n' } + 1
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.editor_stats, pluralStringResource(R.plurals.editor_lines_n, lines, Fmt.number(ctx, lines)), Fmt.number(ctx, value.text.length)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(if (dirty) R.string.editor_unsaved else R.string.editor_clean), style = MaterialTheme.typography.labelMedium,
                            color = if (dirty) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (askLeave) AlertDialog(
        onDismissRequest = { askLeave = false },
        title = { Text(stringResource(R.string.editor_leave_title)) },
        text = { Text(stringResource(R.string.editor_leave_body)) },
        confirmButton = { TextButton({ askLeave = false; save(false) { nav.popBackStack() } }) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                TextButton({ askLeave = false }) { Text(stringResource(R.string.cancel)) }
                TextButton({ askLeave = false; saved = value.text; nav.popBackStack() }) { Text(stringResource(R.string.editor_discard), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
    if (askOverwrite) AlertDialog(
        onDismissRequest = { askOverwrite = false },
        title = { Text(stringResource(R.string.editor_changed_title)) },
        text = { Text(stringResource(R.string.editor_changed_body)) },
        confirmButton = { TextButton({ askOverwrite = false; save(true) }) { Text(stringResource(R.string.editor_overwrite)) } },
        dismissButton = { TextButton({ askOverwrite = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
