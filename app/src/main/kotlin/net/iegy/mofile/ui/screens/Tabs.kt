package net.iegy.mofile.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.iegy.mofile.R
import net.iegy.mofile.core.model.NodeRef

data class OpenTabs(val list: List<BrowserVm>, val index: Int) { val current: BrowserVm get() = list[index] }

/** The browser's tabs. Each keeps its own folder, history, selection and scroll. They return after the system closes the app. */
class TabsVm(private val app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val _tabs: MutableStateFlow<OpenTabs>
    val tabs: StateFlow<OpenTabs> get() = _tabs
    val current: BrowserVm get() = _tabs.value.current

    init {
        val before = saved.get<ArrayList<String>>(PLACES).orEmpty()
        val list = before.take(MAX).map { k -> tab(NodeRef.fromKey(k)) }.ifEmpty { listOf(tab(null)) }
        _tabs = MutableStateFlow(OpenTabs(list, (saved.get<Int>(INDEX) ?: 0).coerceIn(list.indices)))
    }

    private fun tab(ref: NodeRef?) = BrowserVm(app).also { vm ->
        if (ref != null) vm.open(ref)
        vm.viewModelScope.launch { vm.state.map { it.location }.distinctUntilChanged().collect { remember() } }
    }

    private fun remember() {
        val t = runCatching { _tabs.value }.getOrNull() ?: return // the first tabs report before the list exists
        saved[PLACES] = ArrayList(t.list.map { it.state.value.location?.key() ?: "" })
        saved[INDEX] = t.index
    }

    /** False when there are as many tabs as fit. */
    fun open(ref: NodeRef?): Boolean {
        val t = _tabs.value
        if (t.list.size >= MAX) return false
        t.current.clearSelection()
        _tabs.value = OpenTabs(t.list + tab(ref), t.list.size)
        remember()
        return true
    }

    fun select(i: Int) {
        val t = _tabs.value
        if (i !in t.list.indices || i == t.index) return
        t.current.clearSelection()
        _tabs.value = t.copy(index = i)
        remember()
    }

    fun close(i: Int) {
        val t = _tabs.value
        if (t.list.size < 2 || i !in t.list.indices) return
        val rest = t.list - t.list[i]
        _tabs.value = OpenTabs(rest, (if (i < t.index) t.index - 1 else t.index).coerceIn(rest.indices))
        t.list[i].viewModelScope.cancel()
        remember()
    }

    override fun onCleared() { _tabs.value.list.forEach { it.viewModelScope.cancel() } }

    companion object {
        const val MAX = 10
        private const val PLACES = "tabs"
        private const val INDEX = "tab"
    }
}

/** Shown from the second tab on, so that one folder costs no space. */
@Composable
fun TabStrip(tabs: TabsVm) {
    val t by tabs.tabs.collectAsState()
    if (t.list.size < 2) return
    val scroll = rememberScrollState()
    LaunchedEffect(t.list.size) { if (t.index == t.list.lastIndex) scroll.animateScrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        t.list.forEachIndexed { i, vm ->
            key(vm) {
                val s by vm.state.collectAsState()
                val on = i == t.index
                val label = if (s.location == null) stringResource(R.string.places) else s.crumbs.lastOrNull()?.second ?: "…"
                Row(
                    Modifier.padding(horizontal = 3.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                        .selectable(on, role = Role.Tab) { tabs.select(i) }.testTag("tab$i").padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, Modifier.widthIn(max = 140.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Filled.Close, stringResource(R.string.tab_close, label), Modifier.clip(RoundedCornerShape(50)).clickable { tabs.close(i) }.padding(12.dp).size(16.dp))
                }
            }
        }
        IconButton({ tabs.open(null) }, enabled = t.list.size < TabsVm.MAX) { Icon(Icons.Filled.Add, stringResource(R.string.tab_new)) }
    }
}
