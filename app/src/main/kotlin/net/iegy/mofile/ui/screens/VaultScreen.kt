package net.iegy.mofile.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.NaturalOrder
import net.iegy.mofile.data.Unlock
import net.iegy.mofile.data.VaultControl
import net.iegy.mofile.storage.vault.Vault
import net.iegy.mofile.storage.vault.VaultItem
import net.iegy.mofile.ui.DestMode
import net.iegy.mofile.ui.DestRequest
import net.iegy.mofile.ui.Fmt
import net.iegy.mofile.ui.KeepPrivate
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.activity
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.FileCell
import net.iegy.mofile.ui.components.FileRow
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.PasswordField
import net.iegy.mofile.ui.rememberAllFilesRequest
import net.iegy.mofile.ui.shareEntries
import net.iegy.mofile.util.Fingerprint

const val MIN_PASSWORD = 8

/** The encrypted vault: making it, opening it, and what is inside. */
@Composable
fun VaultScreen() {
    val c = LocalC.current
    KeepPrivate()
    var reachable by remember { mutableStateOf(c.vault.reachable) }
    // Shown once, kept only here: leaving this screen is the end of it.
    var newCode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (reachable) c.vault.vault.refresh() }
    if (!reachable) {
        val ask = rememberAllFilesRequest { ok -> reachable = ok; if (ok) c.vault.vault.refresh() }
        Column { MoTopBar(stringResource(R.string.vault_title)); EmptyState(Icons.Filled.Lock, stringResource(R.string.vault_needs_access)) { Button(ask) { Text(stringResource(R.string.vault_give_access)) } } }
        return
    }
    val state by c.vault.vault.state.collectAsState()
    val code = newCode
    when {
        code != null -> RecoveryCode(code) { newCode = null }
        state == Vault.State.NONE -> CreateVault { newCode = it }
        state == Vault.State.LOCKED -> OpenVault()
        else -> Contents(onNewCode = { newCode = it })
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        MoTopBar(stringResource(R.string.vault_title))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Two matching passwords of a sensible length; [onSet] gets the password. */
@Composable
private fun NewPassword(button: Int, busy: Boolean, onSet: (String) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val short = a.isNotEmpty() && a.length < MIN_PASSWORD
    val digits = a.length >= MIN_PASSWORD && a.all { it.isDigit() }
    val same = a == b
    val ok = a.length >= MIN_PASSWORD && same && !busy
    PasswordField(a, { a = it }, stringResource(R.string.vault_password_new), Modifier.fillMaxWidth(), if (short) stringResource(R.string.vault_password_short, MIN_PASSWORD) else null, "password_new", last = false)
    if (digits) Note(stringResource(R.string.vault_password_digits))
    PasswordField(b, { b = it }, stringResource(R.string.vault_password_again), Modifier.fillMaxWidth(), if (b.isNotEmpty() && !same && b.length >= a.length) stringResource(R.string.vault_password_differs) else null, "password_again") { if (ok) onSet(a) }
    Button({ onSet(a) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("password_set"), enabled = ok) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text(stringResource(button))
    }
}

@Composable
private fun CreateVault(onCode: (String) -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Page {
        Icon(Icons.Filled.Lock, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.vault_intro), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Note(stringResource(R.string.vault_intro_how))
        Note(stringResource(if (c.vault.outlivesApp) R.string.vault_intro_keeps else R.string.vault_intro_inside))
        NewPassword(R.string.vault_create, busy) { p ->
            busy = true
            scope.launch {
                try { onCode(c.vault.create(p)) } catch (_: Exception) { c.ui.message.value = ctx.getString(R.string.err_io) } finally { busy = false }
            }
        }
    }
}

@Composable
private fun RecoveryCode(code: String, onDone: () -> Unit) {
    val c = LocalC.current
    val ctx = LocalContext.current
    var kept by remember { mutableStateOf(false) }
    var finger by remember { mutableStateOf(false) }
    // Going back would throw away the only sight of this key.
    BackHandler { }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(24.dp).padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.vault_recovery_title), style = MaterialTheme.typography.headlineSmall)
        Note(stringResource(R.string.vault_recovery_body))
        Text(
            code.split('-').chunked(2).joinToString("\n") { it.joinToString("  –  ") },
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(20.dp).testTag("recovery_code"),
            style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Ltr), fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center,
        )
        OutlinedButton({
            val clip = ClipData.newPlainText("MoFile", code)
            // Android 13 then hides it in the clipboard preview.
            if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            c.ui.message.value = ctx.getString(R.string.copied)
        }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.copy)) }
        Row(Modifier.fillMaxWidth().toggleable(kept, role = Role.Checkbox) { kept = it }.testTag("recovery_kept"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(kept, null, Modifier.padding(12.dp))
            Text(stringResource(R.string.vault_recovery_kept))
        }
        Button({ if (c.vault.fingerprint.available() && !c.vault.fingerprint.on(c.vault.vault.vaultId)) finger = true else onDone() }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("recovery_done"), enabled = kept) { Text(stringResource(R.string.vault_continue)) }
    }
    if (finger) AlertDialog(
        onDone, icon = { Icon(Icons.Filled.Fingerprint, null) }, title = { Text(stringResource(R.string.fp_offer)) }, text = { Text(stringResource(R.string.fp_offer_body)) },
        confirmButton = { TextButton({ c.turnOnFingerprint(ctx) { onDone() } }) { Text(stringResource(R.string.fp_turn_on)) } },
        dismissButton = { TextButton(onDone) { Text(stringResource(R.string.not_now)) } },
    )
}

private fun net.iegy.mofile.AppContainer.turnOnFingerprint(ctx: Context, done: () -> Unit) {
    val a = ctx.activity()
    val id = vault.vault.vaultId
    val key = vault.vault.exportKey()
    if (a == null || id == null || key == null) { key?.fill(0); done(); return }
    vault.fingerprint.turnOn(a, id, key) { r ->
        if (r == Fingerprint.Result.FAILED) ui.message.value = ctx.getString(R.string.fp_failed)
        if (r == Fingerprint.Result.OK) ui.message.value = ctx.getString(R.string.fp_is_on)
        done()
    }
}

@Composable
private fun OpenVault() {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var wait by remember { mutableLongStateOf(c.vault.waitLeft()) }
    var recovering by remember { mutableStateOf(false) }
    var aside by remember { mutableStateOf(false) }
    val finger = remember { c.vault.fingerprint.on(c.vault.vault.vaultId) }
    LaunchedEffect(wait > 0) { while (wait > 0) { delay(500); wait = c.vault.waitLeft() } }

    fun askFinger() {
        val a = ctx.activity() ?: return
        c.vault.fingerprint.open(a) { key, r ->
            when {
                key != null -> c.scope.launch { if (!c.vault.unlockWithKey(key)) c.ui.message.value = ctx.getString(R.string.fp_failed) }
                r == Fingerprint.Result.CHANGED -> c.ui.message.value = ctx.getString(R.string.fp_changed)
                r == Fingerprint.Result.FAILED -> c.ui.message.value = ctx.getString(R.string.fp_failed)
            }
        }
    }
    // Asked once by itself. After "use password" it waits for its button.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (finger && !asked) { asked = true; askFinger() } }

    fun submit() {
        if (busy || password.isEmpty()) return
        busy = true; wrong = false
        scope.launch {
            val r = c.vault.unlock(password)
            busy = false; wrong = r == Unlock.WRONG; wait = c.vault.waitLeft()
            if (r == Unlock.WRONG) password = ""
        }
    }
    Page {
        Icon(Icons.Filled.Lock, null, Modifier.size(72.dp).padding(bottom = 8.dp), tint = MaterialTheme.colorScheme.primary)
        val error = when { wait > 0 -> stringResource(R.string.vault_wait, (wait + 999) / 1000); wrong -> stringResource(R.string.err_password); else -> null }
        PasswordField(password, { password = it; wrong = false }, stringResource(R.string.password), Modifier.fillMaxWidth(), error, "vault_password") { submit() }
        Button({ submit() }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("vault_open"), enabled = password.isNotEmpty() && !busy && wait <= 0) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.vault_open))
        }
        if (finger) OutlinedButton({ askFinger() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(Icons.Filled.Fingerprint, null, Modifier.padding(end = 8.dp)); Text(stringResource(R.string.fp_open)) }
        TextButton({ recovering = true }) { Text(stringResource(R.string.vault_forgot)) }
    }
    if (recovering) RecoverDialog(onDismiss = { recovering = false }, onNoKey = { recovering = false; aside = true })
    if (aside) ConfirmDialog(stringResource(R.string.vault_aside_title), stringResource(R.string.vault_aside_body), stringResource(R.string.vault_aside), danger = true, onDismiss = { aside = false }) {
        aside = false
        c.scope.launch { c.vault.fingerprint.off(); if (!c.vault.vault.setAside()) c.ui.message.value = ctx.getString(R.string.err_io) }
    }
}

@Composable
private fun RecoverDialog(onDismiss: () -> Unit, onNoKey: () -> Unit) {
    val c = LocalC.current
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismiss, title = { Text(stringResource(R.string.vault_recover_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.vault_recover_body))
                OutlinedTextField(code, { code = it; error = null }, Modifier.fillMaxWidth().testTag("recover_code"), isError = error != null, supportingText = error?.let { { Text(stringResource(it)) } }, textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr, fontFamily = FontFamily.Monospace))
                TextButton(onNoKey) { Text(stringResource(R.string.vault_no_key)) }
            }
        },
        confirmButton = {
            TextButton({
                busy = true
                c.scope.launch {
                    when (c.vault.recover(code)) {
                        Unlock.OPEN -> { onDismiss(); c.ui.message.value = c.app.getString(R.string.vault_set_new_password) }
                        Unlock.WRONG -> error = R.string.vault_recover_wrong
                        Unlock.WAIT -> error = R.string.vault_wait_short
                    }
                    busy = false
                }
            }, enabled = code.isNotBlank() && !busy) { Text(stringResource(R.string.vault_open)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val FOLDER = "dir:"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Contents(onNewCode: (String) -> Unit) {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by c.vault.vault.items.collectAsState()
    val damaged by c.vault.vault.damaged.collectAsState()
    val pending by c.ui.vaultPending.collectAsState()
    val job by c.vault.job.collectAsState()
    val prefs by c.settings.prefs.collectAsState()
    var path by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Int?>(null) }

    // Folders exist only as part of the files' own paths.
    val inside = remember(items, path) { items.filter { path.isEmpty() || it.meta.folder == path || it.meta.folder.startsWith("$path/") } }
    LaunchedEffect(inside.isEmpty()) { if (inside.isEmpty() && path.isNotEmpty()) path = path.substringBeforeLast('/', "") }
    val shown = remember(inside, path) {
        val rest = { i: VaultItem -> if (path.isEmpty()) i.meta.folder else i.meta.folder.removePrefix(path).trimStart('/') }
        val folders = inside.filter { rest(it).isNotEmpty() }.groupBy { rest(it).substringBefore('/') }.map { (name, l) ->
            Entry(NodeRef(VaultControl.SOURCE, FOLDER + (if (path.isEmpty()) name else "$path/$name")), null, name, true, null, l.sumOf { it.size }, l.maxOf { it.meta.added }, Capabilities())
        }.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        folders + inside.filter { rest(it).isEmpty() }.map { c.vault.entry(it) }
    }
    val byId = remember(items) { items.associateBy { it.id } }
    fun model(e: Entry): Any? = byId[e.ref.id]?.let { c.vault.uri(it, c.actions.mimeOf(e)) }
    fun files(ids: Set<String>): List<VaultItem> = items.filter { i -> i.id in ids || ids.any { it.startsWith(FOLDER) && (i.meta.folder + "/").startsWith(it.removePrefix(FOLDER) + "/") } }
    fun click(e: Entry) {
        when {
            selected.isNotEmpty() -> selected = if (e.ref.id in selected) selected - e.ref.id else selected + e.ref.id
            e.isDirectory -> path = e.ref.id.removePrefix(FOLDER)
            else -> { c.ui.viewerList.value = shown.filter { !it.isDirectory }; c.ui.viewer.value = e; nav.navigate(Routes.VIEWER) }
        }
    }
    BackHandler(selected.isNotEmpty() || path.isNotEmpty()) { if (selected.isNotEmpty()) selected = emptySet() else path = path.substringBeforeLast('/', "") }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = {
                if (selected.isNotEmpty()) IconButton({ selected = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                else IconButton({ if (path.isNotEmpty()) path = path.substringBeforeLast('/', "") else nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            },
            title = { Text(if (selected.isNotEmpty()) pluralStringResource(R.plurals.selected_n, selected.size, selected.size) else path.substringAfterLast('/').ifEmpty { stringResource(R.string.vault_title) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            actions = {
                if (selected.isNotEmpty()) IconButton({ selected = shown.map { it.ref.id }.toSet() }) { Icon(Icons.Filled.SelectAll, stringResource(R.string.select_all)) }
                else {
                    IconButton({ c.vault.cancel(); c.vault.lock() }, Modifier.testTag("vault_lock")) { Icon(Icons.Filled.Lock, stringResource(R.string.vault_lock_now)) }
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more)) }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable fun Item(label: Int, act: () -> Unit) = DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; act() })
                        if (c.vault.fingerprint.on(c.vault.vault.vaultId)) Item(R.string.fp_turn_off) { c.vault.fingerprint.off(); c.ui.message.value = ctx.getString(R.string.fp_is_off) }
                        else if (c.vault.fingerprint.available()) Item(R.string.fp_turn_on) { c.turnOnFingerprint(ctx) {} }
                        Item(R.string.vault_auto_lock) { dialog = R.string.vault_auto_lock }
                        HorizontalDivider()
                        Item(R.string.vault_change_password) { dialog = R.string.vault_change_password }
                        Item(R.string.vault_new_key) { dialog = R.string.vault_new_key }
                    }
                }
            },
        )
        if (path.isEmpty() && items.isNotEmpty()) Text(
            pluralStringResource(R.plurals.review_files, items.size, items.size) + " · " + Fmt.size(ctx, items.sumOf { it.size }),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (damaged > 0) Text(pluralStringResource(R.plurals.vault_damaged, damaged, damaged), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (shown.isEmpty()) EmptyState(Icons.Filled.LockOpen, stringResource(R.string.vault_empty), stringResource(R.string.vault_empty_body))
            else if (prefs.grid) LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.fillMaxSize()) {
                items(shown, key = { it.ref.id }) { e -> FileCell(e, model(e), e.ref.id in selected, { click(e) }, { selected = selected + e.ref.id }) }
            } else LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.ref.id }) { e -> FileRow(e, model(e), e.ref.id in selected, false, onClick = { click(e) }, onLongClick = { selected = selected + e.ref.id }) }
            }
        }
        if (selected.isNotEmpty()) BottomAppBar(Modifier.navigationBarsPadding()) {
            Act(Icons.Filled.LockOpen, R.string.vault_take_out) { dialog = R.string.vault_take_out }
            Act(Icons.Filled.Share, R.string.share) { val l = files(selected).map { c.vault.entry(it) }; scope.launch { c.shareEntries(ctx, l) } }
            Act(Icons.Filled.Delete, R.string.delete_permanently) { dialog = R.string.delete_permanently }
        }
    }

    if (pending.isNotEmpty() && job == null) ConfirmDialog(
        pluralStringResource(R.plurals.vault_add_title, pending.size, pending.size), stringResource(R.string.vault_add_body), stringResource(R.string.vault_add), onDismiss = { c.ui.vaultPending.value = emptyList() },
    ) { val l = pending; c.ui.vaultPending.value = emptyList(); c.vault.add(ctx, l) }

    when (dialog) {
        R.string.vault_take_out -> {
            val ids = files(selected).map { it.id }
            AlertDialog(
                { dialog = null }, title = { Text(pluralStringResource(R.plurals.vault_out_n, ids.size, ids.size)) },
                text = {
                    Column {
                        TextButton({ dialog = null; selected = emptySet(); c.vault.restore(ctx, ids, null) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vault_out_back)) }
                        TextButton({
                            dialog = null; selected = emptySet()
                            c.ui.dest.value = DestRequest(DestMode.VAULT_OUT, vaultIds = ids); nav.navigate(Routes.DEST)
                        }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vault_out_choose)) }
                    }
                },
                confirmButton = { TextButton({ dialog = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        R.string.delete_permanently -> {
            val l = files(selected)
            ConfirmDialog(pluralStringResource(R.plurals.delete_permanent_title, l.size, l.size), stringResource(R.string.delete_permanent_body), stringResource(R.string.delete_permanently), danger = true, onDismiss = { dialog = null }) {
                dialog = null; selected = emptySet()
                c.scope.launch { val n = c.vault.vault.delete(l.map { it.id }); c.ui.message.value = ctx.resources.getQuantityString(R.plurals.deleted_n, n, n) }
            }
        }
        R.string.vault_auto_lock -> {
            val now by c.vault.autoLock.collectAsState()
            AlertDialog(
                { dialog = null }, title = { Text(stringResource(R.string.vault_auto_lock)) },
                text = {
                    Column {
                        listOf(0 to R.string.lock_at_once, 60 to R.string.lock_1, 300 to R.string.lock_5, 900 to R.string.lock_15).forEach { (s, label) ->
                            Row(Modifier.fillMaxWidth().clickable { c.vault.setAutoLock(s); dialog = null }, verticalAlignment = Alignment.CenterVertically) { RadioButton(now == s, null, Modifier.padding(12.dp)); Text(stringResource(label)) }
                        }
                        Note(stringResource(R.string.lock_screen_off))
                    }
                },
                confirmButton = { TextButton({ dialog = null }) { Text(stringResource(R.string.done)) } },
            )
        }
        R.string.vault_change_password -> {
            var busy by remember { mutableStateOf(false) }
            AlertDialog(
                { if (!busy) dialog = null }, title = { Text(stringResource(R.string.vault_change_password)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NewPassword(R.string.save, busy) { p ->
                            busy = true
                            c.scope.launch { val ok = runCatching { c.vault.vault.changePassword(p) }.getOrDefault(false); busy = false; dialog = null; c.ui.message.value = ctx.getString(if (ok) R.string.vault_password_changed else R.string.err_io) }
                        }
                    }
                },
                confirmButton = {}, dismissButton = { TextButton({ dialog = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
            )
        }
        R.string.vault_new_key -> ConfirmDialog(stringResource(R.string.vault_new_key), stringResource(R.string.vault_new_key_body), stringResource(R.string.vault_continue), onDismiss = { dialog = null }) {
            dialog = null
            scope.launch { runCatching { c.vault.vault.newRecoveryKey() }.getOrNull()?.let(onNewCode) }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Act(icon: ImageVector, label: Int, onClick: () -> Unit) {
    Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null)
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

/** Progress of files going into or out of the vault, on every screen. Names stay out of it. */
@Composable
fun VaultBar() {
    val c = LocalC.current
    val ctx = LocalContext.current
    val j = c.vault.job.collectAsState().value ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(if (j.kind == VaultControl.Kind.IN) R.string.vault_moving_in else R.string.vault_moving_out), style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(R.string.archive_progress, Fmt.size(ctx, j.done), Fmt.size(ctx, j.total)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ c.vault.cancel() }) { Text(stringResource(R.string.cancel)) }
            }
            if (j.total > 0) LinearProgressIndicator(progress = { (j.done.toFloat() / j.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
