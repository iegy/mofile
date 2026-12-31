package net.iegy.mofile

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import net.iegy.mofile.ui.MoFileRoot
import net.iegy.mofile.ui.syncLocalRoots
import net.iegy.mofile.ui.theme.MoFileTheme
import net.iegy.mofile.util.Locales

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ROUTE = "route"
    }

    private val c: AppContainer get() = (application as MoFileApp).container
    private var route by mutableStateOf<String?>(null)

    override fun attachBaseContext(newBase: Context) {
        val lang = (newBase.applicationContext as MoFileApp).container.settings.current.language
        super.attachBaseContext(Locales.wrap(newBase, lang))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) route = intent?.getStringExtra(EXTRA_ROUTE)
        setContent {
            val prefs by c.settings.prefs.collectAsState()
            MoFileTheme(prefs.theme) {
                MoFileRoot(c, route) { route = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_ROUTE)?.let { route = it }
    }

    override fun onStart() {
        super.onStart()
        c.vault.back()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) c.vault.left()
    }

    override fun onResume() {
        super.onResume()
        // Permissions can change while we are away (revoked tree, all-files toggle, SD card removed).
        c.scope.launch {
            runCatching { c.syncLocalRoots() }
            runCatching { c.sources.refreshAccess() }
        }
    }
}
