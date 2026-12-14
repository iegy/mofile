package net.iegy.mofile.core.util

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

object Hashing {
    const val BUFFER = 64 * 1024

    fun sha256(input: InputStream, isCancelled: () -> Boolean = { false }): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        while (true) {
            if (isCancelled()) return null
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().toHex()
    }

    /** Streams input to output with a fixed buffer, hashing what was read. Returns (bytes, sha256) or null if cancelled. */
    fun copyHashing(
        input: InputStream,
        output: OutputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: (Long) -> Unit = {},
    ): Pair<Long, String>? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            if (isCancelled()) return null
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            md.update(buf, 0, n)
            total = safeAdd(total, n.toLong())
            onProgress(total)
        }
        output.flush()
        return total to md.digest().toHex()
    }

    fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xff
            sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 0xf])
        }
        return sb.toString()
    }
}
