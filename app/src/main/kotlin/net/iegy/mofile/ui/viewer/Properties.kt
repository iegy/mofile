package net.iegy.mofile.ui.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.data.MediaFacts
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.categoryLabel
import net.iegy.mofile.ui.components.category
import net.iegy.mofile.ui.openInBrowser

@Composable
fun Properties(e: Entry) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var location by remember(e) { mutableStateOf("") }
    var facts by remember(e) { mutableStateOf(MediaFacts()) }
    var hash by remember(e) { mutableStateOf<String?>(null) }
    var hashJob by remember(e) { mutableStateOf<Job?>(null) }
    var hashing by remember(e) { mutableStateOf(false) }
    var cancelHash by remember(e) { mutableStateOf(false) }
    LaunchedEffect(e) {
        e.parent?.let { p -> location = c.actions.breadcrumb(p).joinToString("/") { it.second } }
        facts = c.actions.mediaFacts(e)
    }

    Text(stringResource(R.string.properties), style = MaterialTheme.typography.titleMedium)
    Prop(stringResource(R.string.prop_name), e.name) {
        IconButton({ clip.setText(AnnotatedString(e.name)); c.ui.message.value = ctx.getString(R.string.copied) }) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy_name)) }
    }
    if (e.parent != null) Prop(stringResource(R.string.prop_location), location.ifEmpty { "…" }) {
        e.parent?.let { p -> IconButton({ c.openInBrowser(nav, p, e.ref.key(), fromSearch = true) }) { Icon(Icons.Filled.FolderOpen, stringResource(R.string.open_location)) } }
    }
    Prop(stringResource(R.string.prop_type), stringResource(categoryLabel(e.category())) + if (e.isDirectory) "" else " · " + c.actions.mimeOf(e))
    if (!e.isDirectory) Prop(stringResource(R.string.prop_size), Fmt.size(ctx, e.size) + (e.size?.let { " (" + java.text.NumberFormat.getIntegerInstance().format(it) + " B)" } ?: ""))
    Prop(stringResource(R.string.prop_modified), Fmt.date(ctx, e.modified))
    facts.dimensions?.let { Prop(stringResource(R.string.prop_dimensions), it) }
    facts.duration?.let { Prop(stringResource(R.string.prop_duration), clock(it)) }
    facts.taken?.let { Prop(stringResource(R.string.prop_taken), it) }
    facts.camera?.let { Prop(stringResource(R.string.prop_camera), it) }
    if (e.isDirectory) return
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text("SHA-256", style = MaterialTheme.typography.labelLarge)
    when {
        hash != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            SelectionContainer(Modifier.weight(1f)) { Text(hash!!, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            IconButton({ clip.setText(AnnotatedString(hash!!)); c.ui.message.value = ctx.getString(R.string.copied) }) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy)) }
        }
        hashing -> Column {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton({ cancelHash = true; hashJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
        }
        else -> OutlinedButton({
            hashing = true; cancelHash = false
            hashJob = scope.launch {
                try {
                    val h = c.actions.sha256(e.ref) { cancelHash }
                    if (h == null && !cancelHash) c.ui.message.value = ctx.getString(R.string.err_io)
                    hash = h
                } finally { hashing = false }
            }
        }) { Text(stringResource(R.string.compute_sha256)) }
    }
}

@Composable
private fun Prop(label: String, value: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
        }
        action?.invoke()
    }
}
