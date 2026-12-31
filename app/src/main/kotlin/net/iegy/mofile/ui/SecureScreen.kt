package net.iegy.mofile.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import net.iegy.mofile.BuildConfig

tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/** Keeps screenshots, screen recording and the recent-apps picture out while any vault screen is showing. */
object SecureScreen {
    private var showing = 0
    /** Lets the test build photograph its own screens. The release build ignores it. */
    @Volatile var testing = false

    internal fun change(a: Activity, by: Int) {
        // Two screens overlap while one fades into the next, so they are counted.
        showing += by
        if (showing > 0 && !(BuildConfig.DEBUG && testing)) a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

@Composable
fun KeepPrivate(on: Boolean = true) {
    val a = LocalContext.current.activity() ?: return
    DisposableEffect(a, on) { if (on) SecureScreen.change(a, 1); onDispose { if (on) SecureScreen.change(a, -1) } }
}
