package net.iegy.mofile.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.ops.ConflictPolicy
import net.iegy.mofile.core.ops.OpKind

/** What Copy or Cut picked up, waiting for Paste. */
data class Clip(val move: Boolean, val items: List<Entry>)

/**
 * Pastes straight into [dest] when nothing needs deciding. When something does (a name is taken, no room, a folder into
 * itself) the review screen opens with the question. Pasting a copy beside its original makes a second copy.
 */
suspend fun AppContainer.paste(ctx: Context, nav: NavHostController, clip: Clip, dest: NodeRef) {
    val kind = if (clip.move) OpKind.MOVE else OpKind.COPY
    val refs = clip.items.map { it.ref }
    if (clip.move && clip.items.all { it.parent == dest }) { ui.message.value = ctx.getString(R.string.paste_same_place); return }
    val plan = engine.preflight(kind, refs, dest)
    val beside = clip.items.filter { it.parent == dest }.map { it.ref }.toSet()
    val simple = plan.blockers.isEmpty() && plan.items.none { it.problem != null } && plan.conflicts.all { !clip.move && it.ref in beside }
    ui.clip.compareAndSet(clip, null)
    if (!simple) {
        ui.dest.value = DestRequest(if (clip.move) DestMode.MOVE else DestMode.COPY, refs, presetDest = dest)
        withContext(Dispatchers.Main) { nav.navigate(Routes.DEST) }
        return
    }
    ops.submit(engine.enqueue(plan, ConflictPolicy.KEEP_BOTH, emptyMap(), settings.current.verifyFull), announce = true)
}

@Composable
fun PasteBar(clip: Clip, canPaste: Boolean, onPaste: suspend () -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(clip) { mutableStateOf(false) }
    // Progress in the notification shade is optional: the copy goes on whatever the answer is.
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (clip.move) Icons.Filled.ContentCut else Icons.Filled.ContentCopy, null)
            Text(
                if (clip.items.size == 1) clip.items[0].name else pluralStringResource(R.plurals.clip_n, clip.items.size, clip.items.size),
                Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelLarge,
            )
            Button({
                busy = true
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
                scope.launch { try { onPaste() } finally { busy = false } }
            }, Modifier.testTag("paste"), enabled = canPaste && !busy) {
                Icon(Icons.Filled.ContentPaste, null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.paste_here))
            }
            IconButton({ c.ui.clip.value = null }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
        }
    }
}

/** A running copy or move, on every screen but its own. Quick ones finish before it would show. */
@Composable
fun OpsBar(onOpen: () -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    val all by c.engine.progress.collectAsState()
    val p = c.ops.running?.let { all[it] } ?: return
    var show by remember(p.opId) { mutableStateOf(false) }
    LaunchedEffect(p.opId) { delay(700); show = true }
    if (!show) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.currentName ?: stringResource(R.string.notif_preparing), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(stringResource(R.string.notif_progress_fmt, p.filesDone, p.totalFiles) + " · " + Fmt.size(ctx, p.bytesDone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ c.ops.cancel(p.opId) }) { Text(stringResource(R.string.cancel)) }
            }
            val total = p.totalBytes
            if (total != null && total > 0) LinearProgressIndicator(progress = { (p.bytesDone.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
