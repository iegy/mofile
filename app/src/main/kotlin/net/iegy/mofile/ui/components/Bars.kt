package net.iegy.mofile.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import net.iegy.mofile.R
import net.iegy.mofile.ui.LocalC
import net.iegy.mofile.ui.LocalNav
import net.iegy.mofile.ui.Routes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoTopBar(
    title: String,
    back: Boolean = true,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val nav = LocalNav.current
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (back) IconButton({ onBack?.invoke() ?: nav.popBackStack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
        },
        actions = actions,
    )
}

/** Operations entry point with a badge for running/queued work (spec S07). */
@Composable
fun OpsAction() {
    val c = LocalC.current
    val nav = LocalNav.current
    val active by remember { c.db.operations().observeActiveCount() }.collectAsState(initial = 0)
    IconButton({ nav.navigate(Routes.OPS) { launchSingleTop = true } }) {
        BadgedBox(badge = { if (active > 0) Badge { Text(active.toString()) } }) {
            Icon(Icons.Filled.SwapVert, stringResource(R.string.ops_title))
        }
    }
}
