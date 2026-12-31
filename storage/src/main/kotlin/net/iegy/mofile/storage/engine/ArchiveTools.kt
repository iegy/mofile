package net.iegy.mofile.storage.engine

import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.MissingNextVolumeException
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedDictionarySizeException
import com.github.junrar.exception.WrongPasswordException
import com.github.junrar.io.SeekableReadOnlyByteChannel
import com.github.junrar.rarfile.FileHeader
import com.github.junrar.rarfile.HostSystem
import com.github.junrar.unpack.ComprDataIO
import com.github.junrar.volume.Volume
import com.github.junrar.volume.VolumeHelper
import com.github.junrar.volume.VolumeManager
import kotlinx.coroutines.Dispatchers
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
import net.iegy.mofile.core.zip.ZipGuard
import net.iegy.mofile.core.zip.ZipLimits
import net.iegy.mofile.core.zip.ZipPathCheck
import org.apache.commons.compress.MemoryLimitException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/** Opens ZIP (through [zip]), RAR 1.5 to 7 with its parts, and 7z, with or without a password. Only ZIP can be created. */
class ArchiveTools(private val sources: SourceAccess, private val zip: ZipTools, private val limits: ZipLimits = ZipLimits()) {

    suspend fun list(e: Entry, password: String? = null): ZipListing = when (kind(e.name)) {
        Kind.RAR -> read(e) { b -> rar(b, e, password) { a -> listRar(a, password) } }
        Kind.SEVEN -> read(e) { b -> seven(b, e, password) { f -> list7z(f, password) } }
        else -> zip.list(e)
    }

    private suspend fun read(e: Entry, body: (StorageBackend) -> ZipListing): ZipListing = withContext(Dispatchers.IO) {
        val b = backendFor(e.ref) ?: return@withContext ZipListing(emptyList(), true, false, code = ErrorCode.ACCESS_DENIED)
        try { body(b) } catch (x: Throwable) {
            val code = codeOf(x, tried = null)
            ZipListing(emptyList(), code != ErrorCode.PASSWORD, false, locked = code == ErrorCode.PASSWORD, code = code)
        }
    }

    private fun item(name: String, size: Long?, dir: Boolean, bad: String? = null) =
        ZipItem(name.trimEnd('/'), size, dir, bad ?: (ZipGuard.check(if (dir) name.trimEnd('/') + "/" else name, limits) as? ZipPathCheck.Rejected)?.reason)

    /** Unpacks [selected] paths, or everything when null, into a new folder under [destParent]. */
    suspend fun extract(
        archive: Entry, selected: Set<String>?, destParent: NodeRef, folderName: String,
        onBytes: (Long) -> Unit, cancelled: () -> Boolean, password: String? = null,
    ): ZipOutcome {
        val kind = kind(archive.name)
        if (kind == null || kind == Kind.ZIP) return zip.extract(archive, selected, destParent, folderName, onBytes, cancelled)
        return withContext(Dispatchers.IO) {
            val src = backendFor(archive.ref) ?: return@withContext ZipOutcome(false, ErrorCode.ACCESS_DENIED)
            val db = backendFor(destParent) ?: return@withContext ZipOutcome(false, ErrorCode.ACCESS_DENIED)
            // Known before anything is written: the password, the size and the room for it.
            val listing = list(archive, password)
            if (listing.locked) return@withContext ZipOutcome(false, ErrorCode.PASSWORD)
            if (listing.unsupported) return@withContext ZipOutcome(false, listing.code ?: ErrorCode.UNAVAILABLE)
            fun wanted(path: String) = selected == null || selected.any { path == it || path.startsWith("$it/") }
            val need = listing.items.filter { wanted(it.path) }.fold(0L) { a, i -> safeAdd(a, i.size ?: 0) }
            if (listing.truncated || need > limits.maxTotalBytes) return@withContext ZipOutcome(false, ErrorCode.TOO_LARGE)
            db.freeSpace(destParent)?.let { if (it < need) return@withContext ZipOutcome(false, ErrorCode.NO_SPACE) }
            val root = when (val r = ExtractFolder.create(db, destParent, folderName)) {
                is StorageResult.Ok -> r.value
                is StorageResult.Failure -> return@withContext ZipOutcome(false, r.code)
                is StorageResult.Unsupported -> return@withContext ZipOutcome(false, ErrorCode.UNAVAILABLE)
            }
            val folder = ExtractFolder(db, root, limits, onBytes, cancelled)
            try {
                if (kind == Kind.RAR) rar(src, archive, password) { a -> extractRar(a, folder, ::wanted) }
                else seven(src, archive, password) { f -> extract7z(f, folder, ::wanted) }
            } catch (x: Throwable) {
                folder.code = folder.code ?: codeOf(x, password)
            }
            if (folder.code == ErrorCode.PASSWORD && folder.written == 0) {
                db.delete(root.ref) // new, ours, and holding nothing but empty folders
                return@withContext ZipOutcome(false, ErrorCode.PASSWORD)
            }
            ZipOutcome(folder.code == null, folder.code, root, folder.written, folder.rejected)
        }
    }

    private suspend fun backendFor(ref: NodeRef): StorageBackend? {
        val s = sources.source(ref.sourceId) ?: return null
        return if (sources.accessOf(s) == AccessState.GRANTED) sources.backendFor(s) else null
    }

    /** What went wrong, in terms the person can act on. [tried] is the password that was given. */
    private fun codeOf(x: Throwable, tried: String?): ErrorCode {
        val chain = generateSequence(x) { it.cause }.take(8).toList()
        return when {
            chain.any { it is WrongPasswordException || it is PasswordRequiredException } -> ErrorCode.PASSWORD
            chain.any { it is MissingNextVolumeException } -> ErrorCode.PART_MISSING
            chain.any { it is OutOfMemoryError || it is MemoryLimitException || it is UnsupportedDictionarySizeException } -> ErrorCode.TOO_LARGE
            // Old formats have no way to say "wrong password": the content just comes out as nonsense.
            tried != null && chain.any { it is CrcErrorException || it is RarException || it is IOException } -> ErrorCode.PASSWORD
            chain.any { it is NoChannel } -> ErrorCode.UNAVAILABLE
            else -> ErrorCode.UNAVAILABLE
        }
    }

    private class NoChannel : IOException()

    /** Archives ask for a working buffer as big as their dictionary. More than half of the app's memory is refused politely. */
    private val memory: Long get() = Runtime.getRuntime().maxMemory() / 2

    // ---- RAR

    private class Part(private val owner: Archive, val file: Entry, private val ch: FileChannel) : Volume, SeekableReadOnlyByteChannel {
        private var at = 0L
        override fun getArchive() = owner
        override fun getLength() = ch.size()
        override fun getChannel() = this
        override fun getPosition() = at
        override fun setPosition(pos: Long) { at = pos }
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) <= 0) -1 else it[0].toInt() and 0xff }
        override fun read(buffer: ByteArray, off: Int, count: Int): Int = ch.read(ByteBuffer.wrap(buffer, off, count), at).also { if (it > 0) at += it }
        override fun readFully(buffer: ByteArray, count: Int): Int {
            var n = 0
            while (n < count) { val r = read(buffer, n, count - n); if (r <= 0) break; n += r }
            return if (n == 0 && count > 0) -1 else n
        }
        override fun close() = ch.close()
    }

    private fun <T> rar(b: StorageBackend, e: Entry, password: String?, body: (Archive) -> T): T {
        // Whichever part was tapped, reading starts at the first one.
        val first = PART.find(e.name)?.takeIf { it.groupValues[2].toInt() != 1 }?.let { m ->
            val one = "1".padStart(m.groupValues[2].length, '0')
            e.parent?.let { b.findChild(it, m.groupValues[1] + ".part" + one + ".rar").getOrNull() } ?: throw MissingNextVolumeException("first part")
        } ?: e
        val old = PART.find(first.name) == null
        fun part(a: Archive, f: Entry): Volume = Part(a, f, b.openChannel(f.ref).getOrNull() ?: throw NoChannel())
        val parts = VolumeManager { a, last ->
            if (last == null) part(a, first) else {
                val name = VolumeHelper.nextVolumeName((last as Part).file.name, old)
                val dir = first.parent
                if (name == null || dir == null) null else b.findChild(dir, name).getOrNull()?.let { part(a, it) }
            }
        }
        val options = ArchiveOptions.builder().maxDictionarySize(memory).apply { if (password != null) password(password) }.build()
        return Archive(parts, options).use(body)
    }

    private fun nameOf(h: FileHeader) = h.fileName.replace('\\', '/').trimEnd('/') + if (h.isDirectory) "/" else ""
    private fun isLink(h: FileHeader) = h.redirection != null || h.hostOS == HostSystem.unix && h.fileAttr and 0xF000 == 0xA000

    private fun listRar(a: Archive, password: String?): ZipListing {
        val items = ArrayList<ZipItem>()
        // Old archives that hide their names look empty instead of failing.
        if (password == null && a.isEncrypted) return ZipListing(items, false, false, locked = true, code = ErrorCode.PASSWORD)
        var locked = false
        while (true) {
            for (h in a.fileHeaders) {
                if (h.isSplitBefore) continue // continues from the part before
                if (items.size >= limits.maxEntries) return ZipListing(items, false, true)
                locked = locked || h.isEncrypted
                items += item(nameOf(h), if (h.isUnpSizeUnknown) null else h.fullUnpackSize, h.isDirectory, if (isLink(h)) "link" else null)
            }
            a.volume = a.volumeManager.nextVolume(a, a.volume) ?: break
        }
        return ZipListing(items, false, false, locked = locked && password == null)
    }

    private val dataIo by lazy { runCatching { Archive::class.java.getDeclaredField("dataIO").apply { isAccessible = true } }.getOrNull() }

    /**
     * junrar 8.1.2 starts the checksum over at every new part of a RAR 4 archive, so a whole, correct file that crosses
     * parts is called damaged. For those files the checksum is counted here and handed to the library to compare.
     */
    private fun checked(a: Archive, h: FileHeader, o: OutputStream): OutputStream {
        if (!h.isSplitAfter || h.isRar5Container || a.isOldFormat) return o
        val io = dataIo?.get(a) as? ComprDataIO ?: return o
        return object : OutputStream() {
            private val crc = CRC32()
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                o.write(b, off, len)
                crc.update(b, off, len)
                io.setSkipUnpCRC(true)
                io.unpFileCRC = crc.value.toInt().inv().toLong()
            }
        }
    }

    private fun extractRar(a: Archive, out: ExtractFolder, wanted: (String) -> Boolean) {
        val nowhere = object : OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, off: Int, len: Int) {} }
        while (true) {
            // The library steps into the next part only from inside a file. Between files that is done here.
            val h = a.nextFileHeader()
            if (h == null) {
                a.volume = a.volumeManager.nextVolume(a, a.volume) ?: return
                continue
            }
            if (h.isSplitBefore) continue
            if (!out.step()) return
            val name = nameOf(h)
            if (isLink(h)) { if (wanted(name.trimEnd('/'))) out.rejected += name; continue }
            if (!wanted(name.trimEnd('/'))) { if (h.isSplitAfter) a.extractFile(h, checked(a, h, nowhere)); continue }
            if (!out.put(name, h.lastModifiedTime?.toMillis()) { o ->
                    var n = 0L
                    val counted = object : OutputStream() {
                        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); n += len }
                    }
                    try { a.extractFile(h, checked(a, h, counted)) } catch (x: CrcErrorException) { throw if (h.isEncrypted) WrongPasswordException(x) else x }
                    // With a part missing, old archives just end early without a word.
                    if (!h.isUnpSizeUnknown && n < h.fullUnpackSize) throw if (h.isSplitAfter) MissingNextVolumeException(h.fileName) else CrcErrorException()
                }) return
        }
    }

    // ---- 7z

    private fun <T> seven(b: StorageBackend, e: Entry, password: String?, body: (SevenZFile) -> T): T {
        val ch = b.openChannel(e.ref).getOrNull() ?: throw NoChannel()
        return ch.use {
            val f = try {
                SevenZFile.builder().setSeekableByteChannel(it).setMaxMemoryLimitKb((memory / 1024).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    .apply { if (password != null) setPassword(password) }.get()
            } catch (x: IOException) { throw if (password != null) PasswordRequiredException(e.name).initCause(x) else x }
            f.use(body)
        }
    }

    private fun nameOf(x: SevenZArchiveEntry) = x.name.replace('\\', '/').trimEnd('/') + if (x.isDirectory) "/" else ""

    private fun list7z(f: SevenZFile, password: String?): ZipListing {
        val all = f.entries.toList()
        val items = all.take(limits.maxEntries).map { item(nameOf(it), it.size, it.isDirectory) }
        // The names can be open while the content is locked. Asking for one byte tells.
        val locked = password == null && all.firstOrNull { it.hasStream() && it.size > 0 }?.let { x ->
            try { f.getInputStream(x).read(); false } catch (_: PasswordRequiredException) { true } catch (_: IOException) { false }
        } == true
        return ZipListing(items, false, all.size > items.size, locked = locked)
    }

    private fun extract7z(f: SevenZFile, out: ExtractFolder, wanted: (String) -> Boolean) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val x = f.nextEntry ?: return
            if (!out.step()) return
            val name = nameOf(x)
            if (!wanted(name.trimEnd('/')) || x.isAntiItem) continue
            if (!out.put(name, if (x.hasLastModifiedDate) x.lastModifiedDate.time else null) { o ->
                    while (true) { val n = f.read(buf); if (n < 0) break; o.write(buf, 0, n) }
                }) return
        }
    }

    enum class Kind { ZIP, RAR, SEVEN }

    companion object {
        private val PART = Regex("^(.*)\\.part(\\d+)\\.rar$", RegexOption.IGNORE_CASE)

        /** The archives MoFile opens itself. */
        fun kind(name: String): Kind? = when (FileNames.extension(name)) { "zip" -> Kind.ZIP; "rar" -> Kind.RAR; "7z" -> Kind.SEVEN; else -> null }
    }
}
