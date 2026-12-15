package net.iegy.mofile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.components.EmptyState
import net.iegy.mofile.ui.components.MoTopBar
import net.iegy.mofile.ui.openInBrowser

/** Pinned folders (star a folder from its menu in the browser). */
@Composable
fun FavoritesScreen() {
    val c = LocalC.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pinned by remember { c.db.destinations().observePinned() }.collectAsState(initial = emptyList())
    val sources by c.sources.sources.collectAsState(initial = emptyList())
    val labels = remember(sources) { sources.associate { it.id to it.label } }

    Scaffold(topBar = { MoTopBar(stringResource(R.string.sc_favorites)) }) { pad ->
        if (pinned.isEmpty()) {
            Column(Modifier.padding(pad)) { EmptyState(Icons.Outlined.StarOutline, stringResource(R.string.fav_empty), stringResource(R.string.fav_empty_body)) }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(pinned, key = { it.refKey }) { p ->
                Surface(
                    onClick = { NodeRef.fromKey(p.refKey)?.let { c.openInBrowser(nav, it) } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).animateItem(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            labels[p.sourceId]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                        }
                        IconButton({ scope.launch { c.db.destinations().unpin(p.refKey); c.ui.message.value = ctx.getString(R.string.unpinned) } }) {
                            Icon(Icons.Filled.Star, stringResource(R.string.unpin), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}
