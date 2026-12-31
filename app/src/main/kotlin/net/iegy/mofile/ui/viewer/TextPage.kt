package net.iegy.mofile.ui.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import net.iegy.mofile.R

/** Text line by line, so a long file opens at once. Arabic lines read from the right, code lines from the left. */
@Composable
fun TextPage(text: String, more: Boolean, code: Boolean, wrap: Boolean) {
    // One endless line (a packed JSON file) is cut into pieces that can be drawn.
    val lines = remember(text) { text.lines().flatMap { if (it.length > 2_000) it.chunked(2_000) else listOf(it) } }
    val style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content, fontFamily = if (code) FontFamily.Monospace else FontFamily.Default)
    SelectionContainer {
        Box(if (wrap) Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
            LazyColumn(Modifier.navigationBarsPadding(), contentPadding = PaddingValues(16.dp)) {
                items(lines) { Text(it, if (wrap) Modifier.fillMaxWidth() else Modifier, style = style, softWrap = wrap) }
                if (more) item { Text(stringResource(R.string.viewer_text_truncated), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}
