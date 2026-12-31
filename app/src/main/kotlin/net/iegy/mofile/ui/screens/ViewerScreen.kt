package net.iegy.mofile.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.categoryIcon
import net.iegy.mofile.ui.categoryLabel
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.InfoCard
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.category
import net.iegy.mofile.ui.openInBrowser
import net.iegy.mofile.ui.shareEntries

private val TEXT_EXT = setOf("txt", "md", "json", "xml", "csv", "log", "ini", "cfg", "conf", "yml", "yaml", "kt", "java", "py", "js", "ts", "html", "htm", "css", "sh", "srt", "vtt", "properties", "gradle", "sql")

private fun isText(e: Entry): Boolean =
    e.mime?.startsWith("text/") == true || FileNames.extension(e.name) in TEXT_EXT

/** S04: preview (image with zoom, bounded text) and properties; everything else opens through the system chooser. */
@Composable
fun ViewerScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val e = c.ui.viewer.collectAsState().value
    if (e == null) {
        Scaffold(topBar = { MoTopBar("") }) { pad -> Column(Modifier.padding(pad)) { EmptyState(Icons.Filled.FolderOpen, stringResource(R.string.err_not_found)) } }
        return
    }
    val cat = e.category()
    var model by remember(e) { mutableStateOf<Any?>(null) }
    var text by remember(e) { mutableStateOf<Pair<String, Boolean>?>(null) }
    var textFailed by remember(e) { mutableStateOf(false) }
    var location by remember(e) { mutableStateOf("") }
    var hash by remember(e) { mutableStateOf<String?>(null) }
    var hashJob by remember(e) { mutableStateOf<Job?>(null) }
    var hashing by remember(e) { mutableStateOf(false) }
    var cancelHash by remember(e) { mutableStateOf(false) }
    // Entries from search or recent files carry no permissions, so ask the storage before offering Edit.
    var editable by remember(e) { mutableStateOf<Entry?>(null) }

    LaunchedEffect(e) {
        model = if (cat == Category.IMAGE || cat == Category.VIDEO) c.actions.imageModel(e) else null
        e.parent?.let { p -> location = c.actions.breadcrumb(p).joinToString("/") { it.second } }
        if (isText(e)) {
            text = c.actions.textPreview(e.ref)
            textFailed = text == null
            val fresh = (c.actions.stat(e.ref) as? net.iegy.mofile.core.backend.StorageResult.Ok)?.value
            editable = fresh?.takeIf { it.caps.canWrite && (it.size ?: 0L) <= net.iegy.mofile.data.EDIT_MAX_BYTES && text != null }
        }
    }

    val isApk = cat == Category.APK
    fun openWith() = scope.launch {
        // Android lets an app start an install only when it declares that permission, and only the full edition does.
        if (isApk && !c.access.fullFlavor) { c.ui.message.value = ctx.getString(R.string.apk_full_only); return@launch }
        val uri = c.actions.contentUri(e)
        if (uri == null) { c.ui.message.value = ctx.getString(R.string.err_unavailable); return@launch }
        val view = c.actions.openIntent(e, uri)
        val i = if (isApk) view else Intent.createChooser(view, ctx.getString(R.string.open_with))
        runCatching { ctx.startActivity(i) }.onFailure { c.ui.message.value = ctx.getString(R.string.err_no_app) }
    }

    Scaffold(topBar = {
        MoTopBar(e.name, actions = {
            editable?.let { f ->
                IconButton({ c.ui.editor.value = f; nav.navigate(Routes.EDITOR) }, Modifier.testTag("viewer_edit")) { Icon(Icons.Filled.Edit, stringResource(R.string.edit)) }
            }
            IconButton({ scope.launch { c.shareEntries(ctx, listOf(e)) } }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
            IconButton({ openWith() }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.open_with)) }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            when {
                cat == Category.IMAGE && model != null -> ZoomableImage(model!!, e.name)
                cat == Category.VIDEO && model != null -> Box(Modifier.fillMaxWidth().heightIn(max = 320.dp), contentAlignment = Alignment.Center) {
                    AsyncImage(model, e.name, Modifier.fillMaxWidth())
                }
                text != null -> {
                    val (t, more) = text!!
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp).horizontalScroll(rememberScrollState())) {
                        SelectionContainer { Text(t, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    }
                    if (more) Text(stringResource(R.string.viewer_text_truncated), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(categoryIcon(cat), null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(if (textFailed) R.string.viewer_cant_read else if (isApk) R.string.apk_note else R.string.viewer_no_preview), style = MaterialTheme.typography.bodyMedium)
                    Button({ openWith() }) { Text(stringResource(if (isApk) R.string.apk_install else R.string.open_with)) }
                }
            }
            InfoCard {
                Text(stringResource(R.string.properties), style = MaterialTheme.typography.titleMedium)
                Prop(stringResource(R.string.prop_name), e.name) {
                    IconButton({ clip.setText(AnnotatedString(e.name)); c.ui.message.value = ctx.getString(R.string.copied) }) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy_name)) }
                }
                Prop(stringResource(R.string.prop_location), location.ifEmpty { "…" }) {
                    e.parent?.let { p -> IconButton({ c.openInBrowser(nav, p, e.ref.key(), fromSearch = true) }) { Icon(Icons.Filled.FolderOpen, stringResource(R.string.open_location)) } }
                }
                Prop(stringResource(R.string.prop_type), stringResource(categoryLabel(cat)) + " · " + c.actions.mimeOf(e))
                if (!e.isDirectory) Prop(stringResource(R.string.prop_size), Fmt.size(ctx, e.size) + (e.size?.let { " (" + java.text.NumberFormat.getIntegerInstance().format(it) + " B)" } ?: ""))
                Prop(stringResource(R.string.prop_modified), Fmt.date(ctx, e.modified))
                if (!e.isDirectory) {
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
            }
        }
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

@Composable
private fun ZoomableImage(model: Any, description: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 560.dp)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f }) },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model, description,
            Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        )
    }
}
