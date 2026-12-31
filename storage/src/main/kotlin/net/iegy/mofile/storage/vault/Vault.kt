package net.iegy.mofile.storage.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageBackend
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.backend.getOrNull
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.util.safeAdd
import net.iegy.mofile.core.vault.Kdf
import net.iegy.mofile.core.vault.VaultKeys
import net.iegy.mofile.core.vault.VaultMeta
import net.iegy.mofile.core.vault.VaultReader
import net.iegy.mofile.core.vault.VaultWriter
import net.iegy.mofile.storage.engine.SourceAccess
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class VaultItem(val id: String, val meta: VaultMeta, val size: Long)

/** [kept]: names whose encrypted copy is safe in the vault but whose original could not be removed. */
data class VaultAdded(val added: Int, val failed: Int, val kept: Int, val code: ErrorCode?)
data class VaultRestored(val restored: Int, val failed: Int, val noPlace: Int, val code: ErrorCode?, val folders: Set<NodeRef>)

/**
 * The encrypted vault. It is a plain folder of encrypted files plus a key file, so it survives removing the app and can
 * be copied to another phone; without the password or the recovery key it is noise. The master key lives in memory only
 * while the vault is open.
 *
 * [dir] holds the vault, [safeCopy] a second copy of the key file inside the app: the files are worthless without it.
 */
class Vault(private val dir: File, private val safeCopy: File, private val sources: SourceAccess, private val kdf: Kdf = Kdf()) {
    enum class State { NONE, LOCKED, OPEN }

    private val keyFiles = listOf(File(dir, "keys.mfk"), File(dir, "keys.bak"), safeCopy)
    private val lane = Mutex()
    @Volatile private var master: ByteArray? = null
    private val open: MutableSet<VaultReader> = ConcurrentHashMap.newKeySet()

    private val _state = MutableStateFlow(if (readKeys() == null) State.NONE else State.LOCKED)
    val state: StateFlow<State> = _state
    private val _items = MutableStateFlow<List<VaultItem>>(emptyList())
    val items: StateFlow<List<VaultItem>> = _items
    /** Files in the vault that this key can't read. */
    val damaged = MutableStateFlow(0)

    /** The folder can appear (storage access given) or disappear while the app runs. */
    fun refresh() { if (master == null) _state.value = if (readKeys() == null) State.NONE else State.LOCKED }

    private fun readKeys(): VaultKeys? = keyFiles.firstNotNullOfOrNull { f -> runCatching { VaultKeys.decode(f.readBytes()) }.getOrNull() }

    private fun atomically(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".new")
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun writeKeys(k: VaultKeys) {
        val b = k.encode()
        keyFiles.forEach { atomically(it, b) }
        check(VaultKeys.decode(keyFiles[0].readBytes()) != null)
    }

    val vaultId: String? get() = readKeys()?.vaultId?.joinToString("") { "%02x".format(it) }

    /** Makes a new vault and opens it. Returns the recovery key, which is shown once and stored nowhere. */
    suspend fun create(password: String): String = withContext(Dispatchers.IO) {
        lane.withLock {
            check(readKeys() == null) { "a vault already exists" }
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder")
            runCatching { File(dir, ".nomedia").createNewFile() }
            val c = VaultKeys.create(password, kdf)
            writeKeys(c.keys)
            opened(c.master)
            c.recovery
        }
    }

    suspend fun unlock(password: String): Boolean = tryOpen { it.unlock(password) }
    suspend fun unlockWithRecovery(code: String): Boolean = tryOpen { it.unlockWithRecovery(code) }
    /** For the fingerprint: [key] was kept by the phone's own key store. */
    suspend fun unlockWithKey(key: ByteArray): Boolean = tryOpen { k -> key.takeIf { k.accepts(it) }?.clone() }

    private suspend fun tryOpen(f: (VaultKeys) -> ByteArray?): Boolean = withContext(Dispatchers.IO) {
        lane.withLock {
            val keys = readKeys() ?: run { refresh(); return@withLock false }
            val m = f(keys) ?: return@withLock false
            // Heal whichever copy of the key file went missing.
            val b = keys.encode()
            keyFiles.forEach { file -> runCatching { if (!file.isFile || !file.readBytes().contentEquals(b)) atomically(file, b) } }
            opened(m)
            true
        }
    }

    private fun opened(m: ByteArray) {
        dir.listFiles { f -> f.name.endsWith(TMP) }?.forEach { it.delete() } // left by an interrupted move; the original is still in its place
        var bad = 0
        val list = dir.listFiles { f -> f.name.endsWith(EXT) }.orEmpty().mapNotNull { f ->
            try { VaultReader(FileChannel.open(f.toPath(), StandardOpenOption.READ), m).use { VaultItem(f.name.removeSuffix(EXT), it.meta, it.size) } }
            catch (_: Exception) { bad++; null }
        }
        master = m
        damaged.value = bad
        _items.value = list.sortedByDescending { it.meta.added }
        _state.value = State.OPEN
    }

    /**
     * A private copy of the key. [lock] clears the original while others may be using it; a copy taken as it was being
     * cleared is thrown away, so nothing is ever encrypted with half a key.
     */
    private fun key(): ByteArray? { val m = master ?: return null; val copy = m.clone(); return if (master === m) copy else null }

    /** Forgets the key at once. Anything still being read fails from here on. */
    fun lock() {
        val m = master
        master = null
        open.toList().forEach { runCatching { it.close() } }
        open.clear()
        m?.fill(0)
        _items.value = emptyList()
        damaged.value = 0
        _state.value = if (readKeys() == null) State.NONE else State.LOCKED
    }

    /** A copy of the master key for the fingerprint slot. The caller wipes it. */
    fun exportKey(): ByteArray? = key()

    suspend fun changePassword(password: String): Boolean = withContext(Dispatchers.IO) {
        lane.withLock { val m = key() ?: return@withLock false; writeKeys(readKeys()!!.withPassword(m, password, kdf)); true }
    }

    suspend fun newRecoveryKey(): String? = withContext(Dispatchers.IO) {
        lane.withLock { val m = key() ?: return@withLock null; val (k, code) = readKeys()!!.withNewRecovery(m); writeKeys(k); code }
    }

    /** Puts an unusable vault aside (nothing is deleted) so that a new one can be made. */
    suspend fun setAside(): Boolean = withContext(Dispatchers.IO) {
        lane.withLock {
            lock()
            val to = File(dir.parentFile, dir.name + "-old-" + System.currentTimeMillis())
            val ok = !dir.exists() || dir.renameTo(to)
            if (ok) { runCatching { atomically(File(to, "keys.mfk"), safeCopy.readBytes()) }; safeCopy.delete() }
            refresh()
            ok
        }
    }

    private fun file(id: String) = File(dir, id + EXT)

    /** Decrypts on the fly, in memory. Closed for good when the vault locks. */
    fun reader(id: String): VaultReader? {
        val m = key() ?: return null
        val r = runCatching { VaultReader(FileChannel.open(file(id).toPath(), StandardOpenOption.READ), m) }.getOrNull() ?: return null
        open += r
        if (master == null) { r.close(); open -= r; return null }
        return r
    }
    fun done(r: VaultReader) { open -= r; runCatching { r.close() } }

    fun stream(id: String): InputStream? {
        val r = reader(id) ?: return null
        val s = r.stream()
        return object : InputStream() {
            override fun read() = s.read()
            override fun read(b: ByteArray, off: Int, len: Int) = s.read(b, off, len)
            override fun close() = done(r)
        }
    }

    private suspend fun backendFor(ref: NodeRef): StorageBackend? {
        val s = sources.source(ref.sourceId) ?: return null
        return if (sources.accessOf(s) == AccessState.GRANTED) sources.backendFor(s) else null
    }

    private class Stop(val code: ErrorCode) : Exception()

    /**
     * Moves files and whole folders in. Each file is encrypted, read back and compared with the original before the
     * original is deleted, so stopping half way never loses anything.
     */
    suspend fun add(refs: List<NodeRef>, onProgress: (Long, Long) -> Unit, stop: () -> Boolean): VaultAdded = withContext(Dispatchers.IO) {
        val cancelled = { stop() || master == null }
        lane.withLock {
            class Todo(val b: StorageBackend, val e: Entry, val folder: String, val origin: String?)
            val todo = ArrayList<Todo>()
            val folders = ArrayList<Pair<StorageBackend, NodeRef>>() // parents before children
            var added = 0; var failed = 0; var kept = 0; var code: ErrorCode? = null
            fun walk(b: StorageBackend, e: Entry, folder: String, origin: String?) {
                if (cancelled()) throw Stop(ErrorCode.CANCELLED)
                if (!e.isDirectory) { todo += Todo(b, e, folder, origin); return }
                val inside = if (folder.isEmpty()) e.name else "$folder/${e.name}"
                val kids = b.list(e.ref).getOrNull()
                if (kids == null) { failed++; code = ErrorCode.ACCESS_DENIED; return }
                folders += b to e.ref
                kids.forEach { walk(b, it, inside, origin) }
            }
            try {
                for (r in refs) {
                    val b = backendFor(r)
                    val e = b?.stat(r)?.getOrNull()
                    if (b == null || e == null) { failed++; code = ErrorCode.NOT_FOUND; continue }
                    walk(b, e, "", e.parent?.key())
                }
                val total = todo.fold(0L) { a, t -> safeAdd(a, t.e.size ?: 0) }
                // One file is in both places at a time, but the vault may be on another volume, where everything has to fit.
                if (dir.usableSpace < (todo.maxOfOrNull { it.e.size ?: 0 } ?: 0) + MARGIN) throw Stop(ErrorCode.NO_SPACE)
                var done = 0L
                for (t in todo) {
                    if (cancelled()) throw Stop(ErrorCode.CANCELLED)
                    val before = done
                    when (val c = addOne(t.b, t.e, t.folder, t.origin, { onProgress(before + it, total) }, cancelled)) {
                        null -> added++
                        KEPT -> { added++; kept++ }
                        ErrorCode.CANCELLED, ErrorCode.NO_SPACE -> throw Stop(c)
                        else -> { failed++; code = c }
                    }
                    done = safeAdd(done, t.e.size ?: 0)
                    onProgress(done, total)
                }
            } catch (s: Stop) { code = s.code }
            // Only folders that are empty now, deepest first: whatever could not be moved keeps its place.
            folders.asReversed().forEach { (b, ref) -> b.deleteEmptyDirectory(ref) }
            VaultAdded(added, failed, kept, code)
        }
    }

    private fun addOne(b: StorageBackend, e: Entry, folder: String, origin: String?, onBytes: (Long) -> Unit, cancelled: () -> Boolean): ErrorCode? {
        val m = key() ?: return ErrorCode.CANCELLED
        if (!e.caps.canDelete) return ErrorCode.ACCESS_DENIED
        val id = UUID.randomUUID().toString().replace("-", "")
        val tmp = File(dir, id + TMP)
        val meta = VaultMeta(e.name, folder, e.mime, e.modified, System.currentTimeMillis(), origin)
        try {
            val input = b.openRead(e.ref).getOrNull() ?: return ErrorCode.NOT_FOUND
            val hash = MessageDigest.getInstance("SHA-256")
            var n = 0L
            FileOutputStream(tmp).use { file ->
                val w = VaultWriter(m, meta, object : java.io.FilterOutputStream(file.buffered(256 * 1024)) {
                    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                    override fun close() { flush(); file.fd.sync() }
                })
                input.use { i ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) return ErrorCode.CANCELLED
                        val r = i.read(buf)
                        if (r < 0) break
                        hash.update(buf, 0, r); w.write(buf, 0, r); n += r
                        onBytes(n)
                    }
                }
                w.close()
            }
            // Read back what is really on the storage, through the same door it will be read with later.
            val check = MessageDigest.getInstance("SHA-256")
            VaultReader(FileChannel.open(tmp.toPath(), StandardOpenOption.READ), m).use { r ->
                r.verifyEnd()
                val s = r.stream(); val buf = ByteArray(256 * 1024)
                while (true) { if (cancelled()) return ErrorCode.CANCELLED; val k = s.read(buf); if (k < 0) break; check.update(buf, 0, k) }
            }
            if (!hash.digest().contentEquals(check.digest())) return ErrorCode.VERIFY_FAILED
            val now = b.stat(e.ref).getOrNull() ?: return ErrorCode.NOT_FOUND
            if (now.size != null && now.size != n || now.modified != e.modified) return ErrorCode.SOURCE_CHANGED
            if (!tmp.renameTo(file(id))) return ErrorCode.IO
            if (master != null) _items.value = listOf(VaultItem(id, meta, n)) + _items.value
            return if (b.delete(e.ref) is StorageResult.Ok) null else KEPT
        } catch (x: IOException) {
            return if (dir.usableSpace < MARGIN) ErrorCode.NO_SPACE else ErrorCode.IO
        } finally { tmp.delete() }
    }

    /** Puts files back where they came from ([dest] null) or into [dest], with their folders and dates, then out of the vault. */
    suspend fun restore(ids: Collection<String>, dest: NodeRef?, onProgress: (Long, Long) -> Unit, cancelled: () -> Boolean): VaultRestored = withContext(Dispatchers.IO) {
        lane.withLock {
            val list = _items.value.filter { it.id in ids }
            val total = list.fold(0L) { a, i -> safeAdd(a, i.size) }
            var done = 0L; var ok = 0; var failed = 0; var noPlace = 0; var code: ErrorCode? = null
            val touched = HashSet<NodeRef>()
            for (i in list) {
                if (cancelled()) { code = ErrorCode.CANCELLED; break }
                val base = dest ?: i.meta.origin?.let { NodeRef.fromKey(it) }
                val b = base?.let { backendFor(it) }
                if (base == null || b == null || b.stat(base).getOrNull()?.isDirectory != true) { noPlace++; continue }
                val before = done
                val c = restoreOne(b, base, i, { onProgress(before + it, total) }, cancelled, touched)
                if (c == null) ok++ else { failed++; code = c }
                if (c == ErrorCode.CANCELLED || c == ErrorCode.NO_SPACE) break
                done += i.size
            }
            VaultRestored(ok, failed, noPlace, code, touched)
        }
    }

    private fun restoreOne(b: StorageBackend, base: NodeRef, i: VaultItem, onBytes: (Long) -> Unit, cancelled: () -> Boolean, touched: MutableSet<NodeRef>): ErrorCode? {
        b.freeSpace(base)?.let { if (it < i.size) return ErrorCode.NO_SPACE }
        var at = base
        touched += at
        for (seg in i.meta.folder.split('/').filter { it.isNotEmpty() }) {
            val there = b.findChild(at, seg).getOrNull()
            at = when {
                there == null -> b.createExclusive(at, seg, null, directory = true).getOrNull()?.ref ?: return ErrorCode.IO
                there.isDirectory -> there.ref
                else -> return ErrorCode.ALREADY_EXISTS
            }
            touched += at
        }
        val taken = b.list(at).getOrNull()?.map { it.name.lowercase() }?.toSet() ?: return ErrorCode.IO
        val name = FileNames.keepBothName(i.meta.name) { it.lowercase() in taken } ?: return ErrorCode.ALREADY_EXISTS
        val tmp = b.createExclusive(at, ".mofile-tmp-" + UUID.randomUUID().toString().take(8) + "-" + name.takeLast(60), i.meta.mime, directory = false, assumeAbsent = true).getOrNull() ?: return ErrorCode.IO
        var whole = false
        try {
            val out = b.openWrite(tmp.ref).getOrNull() ?: return ErrorCode.IO
            var n = 0L
            out.use { o ->
                (stream(i.id) ?: return ErrorCode.IO).use { s ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) return ErrorCode.CANCELLED
                        val r = s.read(buf)
                        if (r < 0) break
                        o.write(buf, 0, r); n += r
                        onBytes(n)
                    }
                }
            }
            b.sync(tmp.ref)
            if (n != i.size || b.stat(tmp.ref).getOrNull()?.size.let { it != null && it != n }) return ErrorCode.VERIFY_FAILED
            val final = b.rename(tmp.ref, name).getOrNull() ?: return ErrorCode.IO
            whole = true
            i.meta.modified?.let { b.setModified(final.ref, it) }
            // Only now does the encrypted copy go.
            file(i.id).delete()
            _items.value = _items.value.filter { it.id != i.id }
            return null
        } catch (_: IOException) { return ErrorCode.IO } finally { if (!whole) b.delete(tmp.ref) }
    }

    suspend fun delete(ids: Collection<String>): Int = withContext(Dispatchers.IO) {
        lane.withLock {
            val gone = ids.filter { master != null && file(it).delete() }.toSet()
            _items.value = _items.value.filter { it.id !in gone }
            gone.size
        }
    }

    companion object {
        const val DIR = ".MoFileVault"
        private const val EXT = ".mfv"
        private const val TMP = ".tmp"
        private const val MARGIN = 32L * 1024 * 1024
        /** Not an error of its own: the copy is safe, the original just would not go. */
        private val KEPT = ErrorCode.UNKNOWN
    }
}
