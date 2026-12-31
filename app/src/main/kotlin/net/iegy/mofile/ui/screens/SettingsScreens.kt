package net.iegy.mofile.ui.screens

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.BuildConfig
import net.iegy.mofile.R
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.data.AppLanguage
import net.iegy.mofile.data.Density
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes
import net.iegy.mofile.ui.components.ConfirmDialog
import net.iegy.mofile.ui.components.InfoCard
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.components.SectionTitle
import net.iegy.mofile.ui.rememberAllFilesRequest
import net.iegy.mofile.ui.rememberFolderPicker
import net.iegy.mofile.ui.theme.ThemeMode
import net.iegy.mofile.util.Locales

/** S12: language, theme, density, privacy (history, index, cache), thresholds, access and about. */
@Composable
fun SettingsScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val p by c.settings.prefs.collectAsState()
    var confirm by remember { mutableStateOf<Pair<Int, suspend () -> Unit>?>(null) }
    var cacheMb by remember(p.imageCacheMb) { mutableFloatStateOf(p.imageCacheMb.toFloat()) }

    Scaffold(topBar = { MoTopBar(stringResource(R.string.settings_title)) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            SectionTitle(stringResource(R.string.set_appearance))
            ChoiceRow(stringResource(R.string.set_language), listOf(
                AppLanguage.SYSTEM to stringResource(R.string.set_system), AppLanguage.ARABIC to "العربية", AppLanguage.ENGLISH to "English",
            ), p.language) { v ->
                if (v != p.language) { c.settings.update { it.copy(language = v) }; (ctx as? Activity)?.let { Locales.apply(it, v) } }
            }
            ChoiceRow(stringResource(R.string.set_theme), listOf(
                ThemeMode.SYSTEM to stringResource(R.string.set_system), ThemeMode.LIGHT to stringResource(R.string.set_light), ThemeMode.DARK to stringResource(R.string.set_dark),
            ), p.theme) { v -> c.settings.update { it.copy(theme = v) } }
            ChoiceRow(stringResource(R.string.set_density), listOf(
                Density.COMFORTABLE to stringResource(R.string.set_comfortable), Density.COMPACT to stringResource(R.string.set_compact),
            ), p.density) { v -> c.settings.update { it.copy(density = v) } }
            Toggle(stringResource(R.string.set_grid), null, p.grid) { v -> c.settings.update { it.copy(grid = v) } }

            SectionTitle(stringResource(R.string.set_browsing))
            Toggle(stringResource(R.string.show_hidden), null, p.showHidden) { v -> c.settings.update { it.copy(showHidden = v) } }
            Toggle(stringResource(R.string.folders_first), null, p.foldersFirst) { v -> c.settings.update { it.copy(foldersFirst = v) } }
            Toggle(stringResource(R.string.set_two_panes), stringResource(R.string.set_two_panes_desc), p.twoPane) { v -> c.settings.update { it.copy(twoPane = v) } }
            Toggle(stringResource(R.string.set_show_recent), stringResource(R.string.set_show_recent_desc), p.showRecent) { v -> c.settings.update { it.copy(showRecent = v) } }
            Toggle(stringResource(R.string.verify_full), stringResource(R.string.verify_full_desc), p.verifyFull) { v -> c.settings.update { it.copy(verifyFull = v) } }

            SectionTitle(stringResource(R.string.set_privacy))
            Toggle(stringResource(R.string.set_learn_dest), stringResource(R.string.set_learn_dest_desc), p.learnDestinations) { v -> c.settings.update { it.copy(learnDestinations = v) } }
            Action(stringResource(R.string.set_clear_dest)) { confirm = R.string.set_clear_dest to { c.db.destinations().clear() } }
            Action(stringResource(R.string.set_clear_index), stringResource(R.string.set_clear_index_desc)) {
                confirm = R.string.set_clear_index to { c.db.index().clear(); c.indexer.scanAll(force = true) }
            }
            Action(stringResource(R.string.set_clear_filters)) { confirm = R.string.set_clear_filters to { c.db.filters().clear() } }
            Action(stringResource(R.string.set_clear_ops)) { confirm = R.string.set_clear_ops to { c.db.operations().clearFinished() } }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.set_image_cache, cacheMb.toInt()))
                Slider(cacheMb, { cacheMb = it }, valueRange = 16f..1024f, onValueChangeFinished = { c.settings.update { it.copy(imageCacheMb = cacheMb.toInt()) } })
                Text(stringResource(R.string.set_image_cache_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ confirm = R.string.set_clear_cache to { c.wipeImageCache() } }) { Text(stringResource(R.string.set_clear_cache)) }
            }

            SectionTitle(stringResource(R.string.set_space))
            Stepper(stringResource(R.string.set_old_days, p.oldDays), p.oldDays, listOf(30, 60, 90, 180, 365)) { v -> c.settings.update { it.copy(oldDays = v) } }
            Stepper(stringResource(R.string.set_large_mb, p.largeMb), p.largeMb, listOf(100, 250, 500, 1000, 2000)) { v -> c.settings.update { it.copy(largeMb = v) } }

            SectionTitle(stringResource(R.string.set_access))
            Nav(stringResource(R.string.sources_title), stringResource(R.string.sources_desc)) { nav.navigate(Routes.SOURCES) }
            SectionTitle(stringResource(R.string.about_title))
            Nav(stringResource(R.string.about_title), stringResource(R.string.credit)) { nav.navigate(Routes.ABOUT) }
            Nav(stringResource(R.string.licenses_title), null) { nav.navigate(Routes.LICENSES) }
        }
    }

    confirm?.let { (title, action) ->
        ConfirmDialog(stringResource(title), stringResource(R.string.set_confirm_body), stringResource(R.string.confirm), danger = true, onDismiss = { confirm = null }) {
            confirm = null
            scope.launch { action(); c.ui.message.value = ctx.getString(R.string.done) }
        }
    }
}

@Composable
private fun <T> ChoiceRow(label: String, options: List<Pair<T, String>>, current: T, onPick: (T) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (v, l) -> FilterChip(v == current, { onPick(v) }, { Text(l) }) }
        }
    }
}

@Composable
private fun Toggle(label: String, desc: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = desc?.let { { Text(it) } },
        trailingContent = { Switch(value, onChange) },
        modifier = Modifier.clickable { onChange(!value) },
    )
}

@Composable
private fun Action(label: String, desc: String? = null, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(label) }, supportingContent = desc?.let { { Text(it) } }, modifier = Modifier.clickable(onClick = onClick))
}

@Composable
private fun Nav(label: String, desc: String?, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = desc?.let { { Text(it) } },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun Stepper(label: String, value: Int, options: List<Int>, onPick: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> FilterChip(o == value, { onPick(o) }, { Text(o.toString()) }) }
        }
    }
}

/** Access sources: granted folders and storage, with re-link and remove (which also wipes that scope's index/history). */
@Composable
fun SourcesScreen() {
    val c = LocalC.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    var remove by remember { mutableStateOf<Source?>(null) }
    var allFiles by remember { mutableStateOf(c.access.allFilesGranted()) }
    val pick = rememberFolderPicker()
    val askAll = rememberAllFilesRequest { ok -> allFiles = ok }
    LaunchedEffect(Unit) { c.sources.refreshAccess() }

    Scaffold(topBar = { MoTopBar(stringResource(R.string.sources_title)) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { Text(stringResource(R.string.sources_body), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(sources, key = { it.id }) { s ->
                ListItem(
                    headlineContent = { Text(s.label) },
                    supportingContent = {
                        Text(
                            stringResource(if (s.kind == SourceKind.SAF_TREE) R.string.place_folder else R.string.place_storage) + " · " +
                                stringResource(when (s.accessState) {
                                    AccessState.GRANTED -> R.string.source_ok
                                    AccessState.REVOKED -> R.string.source_revoked
                                    AccessState.UNAVAILABLE -> R.string.source_unavailable
                                }),
                            color = if (s.accessState == AccessState.GRANTED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    },
                    leadingContent = { Icon(if (s.kind == SourceKind.SAF_TREE) Icons.Filled.Folder else Icons.Filled.SdStorage, null) },
                    trailingContent = {
                        Row {
                            if (s.accessState != AccessState.GRANTED && s.kind == SourceKind.SAF_TREE) IconButton(pick) { Icon(Icons.Filled.Link, stringResource(R.string.relink)) }
                            IconButton({ remove = s }) { Icon(Icons.Filled.Delete, stringResource(R.string.remove)) }
                        }
                    },
                )
            }
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(pick, Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_folder)) }
                    if (c.access.fullFlavor) {
                        HorizontalDivider()
                        Text(stringResource(if (allFiles) R.string.all_files_on else R.string.all_files_off))
                        if (!allFiles) OutlinedButton(askAll, Modifier.fillMaxWidth()) { Text(stringResource(R.string.access_all_files)) }
                        else Text(stringResource(R.string.all_files_revoke_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    remove?.let { s ->
        ConfirmDialog(stringResource(R.string.source_remove_title, s.label), stringResource(R.string.source_remove_body), stringResource(R.string.remove), onDismiss = { remove = null }) {
            remove = null
            scope.launch { c.sources.remove(s.id); c.ui.message.value = ctx.getString(R.string.done) }
        }
    }
}

@Composable
fun AboutScreen() {
    val nav = LocalNav.current
    Scaffold(topBar = { MoTopBar(stringResource(R.string.about_title)) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Image(painterResource(R.drawable.mofile_logo), null, Modifier.size(112.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.GIT_SHA, stringResource(if (BuildConfig.FULL_ACCESS) R.string.flavor_full else R.string.flavor_scoped)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.credit), style = MaterialTheme.typography.titleMedium)
            InfoCard {
                Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.privacy_body), style = MaterialTheme.typography.bodyMedium)
            }
            InfoCard {
                Text(stringResource(R.string.beta_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.beta_body), style = MaterialTheme.typography.bodyMedium)
            }
            TextButton({ nav.navigate(Routes.LICENSES) }) { Text(stringResource(R.string.licenses_title)) }
        }
    }
}

private val LIBRARIES = listOf(
    "Kotlin, kotlinx.coroutines" to "Apache License 2.0 · JetBrains",
    "AndroidX (Core, Activity, Lifecycle, Navigation, Room, DocumentFile, DataStore)" to "Apache License 2.0 · Google / AOSP",
    "Jetpack Compose, Material 3, Material Icons" to "Apache License 2.0 · Google / AOSP",
    "Bouncy Castle (Argon2id)" to "Bouncy Castle License (MIT)",
    "Apache Commons Compress, Commons IO, Commons Lang, Commons Codec" to "Apache License 2.0 · The Apache Software Foundation",
    "XZ for Java" to "0BSD · Tukaani",
    "junrar" to "UnRar License: reads RAR archives, may not be used to create them",
    "SLF4J" to "MIT License · QOS.ch",
    "AndroidX Media3 (ExoPlayer)" to "Apache License 2.0 · Google / AOSP",
    "Coil 3 (coil-compose, coil-video, coil-gif)" to "Apache License 2.0 · Coil contributors",
    "Okio" to "Apache License 2.0 · Square",
)

@Composable
fun LicensesScreen() {
    Scaffold(topBar = { MoTopBar(stringResource(R.string.licenses_title)) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { Text(stringResource(R.string.licenses_body), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
            items(LIBRARIES) { (name, lic) -> ListItem(headlineContent = { Text(name) }, supportingContent = { Text(lic) }) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.licenses_logo)) }, supportingContent = { Text(stringResource(R.string.credit)) }) }
            item { ListItem(headlineContent = { Text(stringResource(R.string.licenses_app)) }, supportingContent = { Text(stringResource(R.string.licenses_app_body)) }) }
        }
    }
}
