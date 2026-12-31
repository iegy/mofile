package net.iegy.mofile.data

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import net.iegy.mofile.AppContainer
import net.iegy.mofile.R
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.model.Capabilities
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.storage.vault.Vault
import net.iegy.mofile.storage.vault.VaultItem
import net.iegy.mofile.ui.errorText
import net.iegy.mofile.ui.foldersChanged
import net.iegy.mofile.util.Fingerprint
import net.iegy.mofile.util.ShareProvider
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class Unlock { OPEN, WRONG, WAIT }

/**
 * The vault as the app uses it: where it lives, when it locks by itself, how its files reach the viewer and other apps,
 * and moves in and out that go on while the person looks around.
 */
class VaultControl(private val app: Application, private val c: AppContainer, private val scope: CoroutineScope) {
    private val sp = app.getSharedPreferences("mofile_vault", Context.MODE_PRIVATE)

    /** Full edition: beside the person's files, so removing MoFile leaves the vault. Scoped edition: only inside the app. */
    val outlivesApp: Boolean get() = c.access.fullFlavor
    val reachable: Boolean get() = !c.access.fullFlavor || c.access.allFilesGranted()

    @Suppress("DEPRECATION")
    val vault: Vault by lazy {
        val dir = if (c.access.fullFlavor) File(Environment.getExternalStorageDirectory(), Vault.DIR) else File(app.filesDir, "vault")
        Vault(dir, File(app.filesDir, "vault-keys.mfk"), c.sources)
    }
    val fingerprint = Fingerprint(app, sp)

    /** Seconds away from MoFile before the vault locks. 0 is at once. */
    val autoLock = MutableStateFlow(sp.getInt("autoLock", 60))
    fun setAutoLock(seconds: Int) { sp.edit().putInt("autoLock", seconds).apply(); autoLock.value = seconds }

    // ---- opening

    /** Milliseconds to wait after too many wrong passwords. */
    fun waitLeft(): Long = (sp.getLong("until", 0) - System.currentTimeMillis()).coerceIn(0, MAX_WAIT)

    private fun counted(ok: Boolean): Unlock {
        if (ok) { sp.edit().remove("wrong").remove("until").apply(); onOpened(); return Unlock.OPEN }
        val n = sp.getInt("wrong", 0) + 1
        val wait = if (n < 5) 0 else (30_000L shl (n - 5).coerceAtMost(5)).coerceAtMost(MAX_WAIT)
        sp.edit().putInt("wrong", n).putLong("until", System.currentTimeMillis() + wait).apply()
        return Unlock.WRONG
    }

    suspend fun unlock(password: String): Unlock = if (waitLeft() > 0) Unlock.WAIT else counted(vault.unlock(password))
    suspend fun recover(code: String): Unlock = if (waitLeft() > 0) Unlock.WAIT else counted(vault.unlockWithRecovery(code))
    suspend fun unlockWithKey(key: ByteArray): Boolean = try { vault.unlockWithKey(key).also { if (it) counted(true) } } finally { key.fill(0) }
    suspend fun create(password: String): String = vault.create(password).also { fingerprint.off(); counted(true) }

    // ---- locking

    private val screenOff = object : BroadcastReceiver() { override fun onReceive(ctx: Context?, i: Intent?) { if (job.value == null) lock() } }
    private var listening = false
    private var leaving: Job? = null
    private var leftAt = 0L
    /** Until then another app may still be reading what was just shared with it. */
    @Volatile private var lentUntil = 0L

    @Synchronized private fun onOpened() {
        if (!listening) { app.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF)); listening = true }
    }

    @Synchronized fun lock() {
        leaving?.cancel(); leaving = null
        lentUntil = 0
        ShareProvider.revokeVault()
        uris.clear()
        vault.lock()
        SingletonImageLoader.get(app).memoryCache?.clear()
        if (listening) { runCatching { app.unregisterReceiver(screenOff) }; listening = false }
    }

    private fun inUse() = job.value != null || SystemClock.elapsedRealtime() < lentUntil || reading.get() > 0 && SystemClock.elapsedRealtime() < leftAt + MAX_WAIT

    /** MoFile went to the background. */
    @Synchronized fun left() {
        if (!listening) return // never opened since the app started
        leftAt = SystemClock.elapsedRealtime()
        leaving?.cancel()
        leaving = scope.launch {
            delay(autoLock.value * 1000L)
            while (inUse()) delay(5_000)
            lock()
        }
    }

    /** Back in front. A sleeping phone may have paused the timer, so the time is checked again. */
    @Synchronized fun back() {
        val away = leaving ?: return
        away.cancel(); leaving = null
        if (SystemClock.elapsedRealtime() - leftAt > autoLock.value * 1000L && !inUse()) lock()
    }

    fun lend() { lentUntil = SystemClock.elapsedRealtime() + 120_000 }

    // ---- reading

    private val uris = ConcurrentHashMap<String, Uri>()
    private val reading = AtomicInteger()
    private val threads by lazy { List(4) { i -> Handler(HandlerThread("vault-read-$i").apply { start() }.looper) } }
    private val turn = AtomicInteger()

    fun entry(i: VaultItem) = Entry(NodeRef(SOURCE, i.id), null, i.meta.name, false, i.meta.mime, i.size, i.meta.modified, Capabilities())
    fun item(ref: NodeRef): VaultItem? = vault.items.value.firstOrNull { it.id == ref.id }

    /** An address for one file that works only while the vault is open. The content is decrypted as it is read, never on disk. */
    fun uri(i: VaultItem, mime: String): Uri = uris.getOrPut(i.id) { ShareProvider.uriForVault(app, i.id, i.meta.name, i.size, mime) }

    fun stream(ref: NodeRef): InputStream? = vault.stream(ref.id)

    /** A file descriptor other parts of Android can jump around in, backed by decrypting on the fly. */
    fun descriptor(id: String): ParcelFileDescriptor? {
        val r = vault.reader(id) ?: return null
        reading.incrementAndGet()
        val closed = AtomicBoolean()
        fun release() { if (closed.compareAndSet(false, true)) { reading.decrementAndGet(); vault.done(r) } }
        return try {
            app.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = r.size
                override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                    try { r.read(offset, data, 0, size).coerceAtLeast(0) } catch (_: java.io.IOException) { throw ErrnoException("read", OsConstants.EIO) }
                override fun onRelease() = release()
            }, threads[Math.floorMod(turn.getAndIncrement(), threads.size)])
        } catch (_: java.io.IOException) { release(); null }
    }

    // ---- moving in and out

    enum class Kind { IN, OUT }
    data class Work(val kind: Kind, val done: Long, val total: Long)
    private val _job = MutableStateFlow<Work?>(null)
    val job: StateFlow<Work?> = _job
    private val stop = AtomicBoolean()
    fun cancel() { stop.set(true) }

    private fun run(kind: Kind, body: suspend ((Long, Long) -> Unit) -> String): Boolean {
        synchronized(stop) { if (_job.value != null) return false; stop.set(false); _job.value = Work(kind, 0, 0) }
        scope.launch {
            var last = 0L
            val text = try {
                body { done, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last > 150) { last = now; _job.value = Work(kind, done, total) }
                }
            } finally { _job.value = null }
            c.ui.message.value = text
        }
        return true
    }

    fun add(ctx: Context, entries: List<Entry>): Boolean = run(Kind.IN) { progress ->
        val r = vault.add(entries.map { it.ref }, progress) { stop.get() }
        c.foldersChanged(entries.mapNotNull { it.parent })
        // Older Android keeps showing the picture in the gallery until it is told the file is gone.
        if (Build.VERSION.SDK_INT < 30) MediaScannerConnection.scanFile(app, entries.map { it.ref.id }.filter { it.startsWith("/") }.toTypedArray(), null, null)
        SingletonImageLoader.get(app).memoryCache?.clear()
        buildString {
            append(ctx.resources.getQuantityString(R.plurals.vault_moved_in, r.added, r.added))
            if (r.failed > 0) append(" · ").append(ctx.getString(R.string.some_failed, r.failed))
            if (r.code != null && r.code != ErrorCode.CANCELLED) append(" · ").append(errorText(ctx, r.code))
            if (r.kept > 0) append(" · ").append(ctx.resources.getQuantityString(R.plurals.vault_kept, r.kept, r.kept))
        }
    }

    fun restore(ctx: Context, ids: List<String>, dest: NodeRef?): Boolean = run(Kind.OUT) { progress ->
        val r = vault.restore(ids, dest, progress) { stop.get() }
        c.foldersChanged(r.folders)
        buildString {
            append(ctx.resources.getQuantityString(R.plurals.vault_restored, r.restored, r.restored))
            if (r.failed > 0) append(" · ").append(ctx.getString(R.string.some_failed, r.failed))
            if (r.code != null && r.code != ErrorCode.CANCELLED) append(" · ").append(errorText(ctx, r.code))
            if (r.noPlace > 0) append(" · ").append(ctx.resources.getQuantityString(R.plurals.vault_no_place, r.noPlace, r.noPlace))
        }
    }

    companion object {
        /** Source id of files that live in the vault. */
        const val SOURCE = "vault"
        private const val MAX_WAIT = 15 * 60_000L
        fun isVault(ref: NodeRef) = ref.sourceId == SOURCE
    }
}
