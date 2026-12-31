package net.iegy.mofile.core.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/** What the vault remembers about a file. It is stored encrypted, so names are as private as contents. */
data class VaultMeta(
    val name: String,
    /** Folders between the place it came from and the file, "" for none. */
    val folder: String,
    val mime: String?,
    val modified: Long?,
    val added: Long,
    /** Key of the folder it was taken from, for putting it back. */
    val origin: String?,
) {
    fun encode(): ByteArray {
        val o = ByteArrayOutputStream()
        DataOutputStream(o).run { writeUTF(name); writeUTF(folder); writeUTF(mime ?: ""); writeLong(modified ?: -1); writeLong(added); writeUTF(origin ?: "") }
        // Rounded up, so the length says next to nothing about the name.
        return o.toByteArray().let { it.copyOf((it.size + 255) / 256 * 256) }
    }

    companion object {
        fun decode(b: ByteArray) = DataInputStream(ByteArrayInputStream(b)).run {
            VaultMeta(readUTF(), readUTF(), readUTF().ifEmpty { null }, readLong().takeIf { it >= 0 }, readLong(), readUTF().ifEmpty { null })
        }
    }
}

/**
 * One encrypted file: magic, salt, sealed [VaultMeta], then the content in 64 KiB pieces, each sealed on its own.
 * A video can therefore be played from the middle without decrypting what comes before. Every file has its own key,
 * and every piece knows its place and whether it is the last one, so moved, missing or changed pieces are noticed.
 */
object VaultFormat {
    internal val MAGIC = "MFV1".toByteArray()
    internal const val SALT = 32
    const val PIECE = 64 * 1024
    internal const val SEALED = PIECE + VaultCrypto.TAG_BYTES
    internal const val MAX_META = 1024 * 1024

    internal fun nonce(index: Long, last: Boolean): ByteArray = ByteBuffer.allocate(VaultCrypto.NONCE_BYTES).put(if (last) 1 else 0).putLong(4, index).array()
    internal fun fileKey(master: ByteArray, salt: ByteArray) = VaultCrypto.hkdf(master, salt, "file")
    internal fun metaKey(master: ByteArray, salt: ByteArray) = VaultCrypto.hkdf(master, salt, "meta")
}

/** Encrypts what is written to it. The file is only whole after [close]. */
class VaultWriter(master: ByteArray, meta: VaultMeta, private val out: OutputStream) : OutputStream() {
    private val key: ByteArray
    private val buf = ByteArray(VaultFormat.PIECE)
    private var used = 0
    private var index = 0L
    private var closed = false

    init {
        val salt = VaultCrypto.random(VaultFormat.SALT)
        key = VaultFormat.fileKey(master, salt)
        val sealed = VaultCrypto.seal(VaultFormat.metaKey(master, salt), meta.encode(), VaultFormat.MAGIC)
        out.write(VaultFormat.MAGIC); out.write(salt); out.write(ByteBuffer.allocate(4).putInt(sealed.size).array()); out.write(sealed)
    }

    private fun flushPiece(last: Boolean) {
        out.write(VaultCrypto.gcm(Cipher.ENCRYPT_MODE, key, VaultFormat.nonce(index++, last)).doFinal(buf, 0, used))
        used = 0
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        var p = off; var left = len
        while (left > 0) {
            if (used == buf.size) flushPiece(last = false) // only when more follows: the last piece is marked at the end
            val n = minOf(left, buf.size - used)
            System.arraycopy(b, p, buf, used, n)
            used += n; p += n; left -= n
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { flushPiece(last = true); out.flush() } finally { buf.fill(0); key.fill(0); out.close() }
    }
}

/** Reads any part of an encrypted file. Throws rather than hand out a single byte that was tampered with. */
class VaultReader(private val ch: FileChannel, master: ByteArray) : Closeable {
    val meta: VaultMeta
    val size: Long
    private val key: ByteArray
    private val start: Long
    private val pieces: Long
    private var held = -1L
    private var piece = ByteArray(0)

    init {
        val head = load(0, VaultFormat.MAGIC.size + VaultFormat.SALT + 4)
        if (!head.copyOf(4).contentEquals(VaultFormat.MAGIC)) throw IOException("not a vault file")
        val salt = head.copyOfRange(4, 4 + VaultFormat.SALT)
        val n = ByteBuffer.wrap(head, 4 + VaultFormat.SALT, 4).int
        if (n !in 1..VaultFormat.MAX_META) throw IOException("damaged header")
        meta = VaultMeta.decode(VaultCrypto.open(VaultFormat.metaKey(master, salt), load(head.size.toLong(), n), VaultFormat.MAGIC) ?: throw IOException("wrong key or damaged"))
        key = VaultFormat.fileKey(master, salt)
        start = head.size.toLong() + n
        val body = ch.size() - start
        pieces = maxOf(1, (body + VaultFormat.SEALED - 1) / VaultFormat.SEALED)
        size = body - pieces * VaultCrypto.TAG_BYTES
        if (size < 0) throw IOException("cut short")
    }

    private fun load(at: Long, n: Int): ByteArray {
        val b = ByteBuffer.allocate(n)
        while (b.hasRemaining()) if (ch.read(b, at + b.position()) < 0) throw EOFException()
        return b.array()
    }

    /** Fills as much of [len] as there is. Returns -1 at the end. */
    @Synchronized fun read(at: Long, to: ByteArray, off: Int, len: Int): Int {
        if (at >= size) return if (len == 0) 0 else -1
        var done = 0
        while (done < len && at + done < size) {
            val i = (at + done) / VaultFormat.PIECE
            if (i != held) {
                val from = i * VaultFormat.SEALED
                val sealed = load(start + from, minOf(VaultFormat.SEALED.toLong(), ch.size() - start - from).toInt())
                piece = try { VaultCrypto.gcm(Cipher.DECRYPT_MODE, key, VaultFormat.nonce(i, i == pieces - 1)).doFinal(sealed) }
                catch (e: GeneralSecurityException) { held = -1; throw IOException("damaged", e) }
                held = i
            }
            val inPiece = ((at + done) % VaultFormat.PIECE).toInt()
            val n = minOf(len - done, piece.size - inPiece)
            System.arraycopy(piece, inPiece, to, off + done, n)
            done += n
        }
        return done
    }

    fun stream(): InputStream = object : InputStream() {
        private var at = 0L
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int = this@VaultReader.read(at, b, off, len).also { if (it > 0) at += it }
        override fun available(): Int = minOf(size - at, Int.MAX_VALUE.toLong()).toInt()
        override fun close() = this@VaultReader.close()
    }

    /** The last piece is checked even when the file is empty. */
    fun verifyEnd() { read(maxOf(0, size - 1), ByteArray(1), 0, 1); if (size == 0L) VaultCrypto.gcm(Cipher.DECRYPT_MODE, key, VaultFormat.nonce(0, true)).doFinal(load(start, VaultCrypto.TAG_BYTES)) }

    @Synchronized override fun close() { ch.close(); piece.fill(0); held = -1; key.fill(0) }
}
