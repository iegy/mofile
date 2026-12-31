package net.iegy.mofile.core.zip

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** [streamName] is the name ZipInputStream(…, ISO_8859_1) reports for the same entry, used to match the two. */
data class ZipInfo(val name: String, val streamName: String, val size: Long, val encrypted: Boolean) {
    val isDirectory: Boolean get() = name.endsWith("/")
}

/**
 * Reads the list at the end of a ZIP file, so a big archive opens at once instead of being unpacked from start to end
 * just to show its names. It also knows sizes, names in old code pages and password protection up front.
 */
object ZipDirectory {
    private const val END = 0x06054b50
    private const val END64 = 0x06064b50
    private const val END64_LOCATOR = 0x07064b50
    private const val ENTRY = 0x02014b50
    private const val MAX_DIRECTORY = 64L * 1024 * 1024

    private class Raw(val bytes: ByteArray, val utf8: Boolean, val unicodeName: String?, val size: Long, val encrypted: Boolean)

    /** Null when this isn't a plain single-file ZIP, or it is damaged: callers then fall back to streaming. */
    fun read(ch: FileChannel): List<ZipInfo>? = try { parse(ch) } catch (e: RuntimeException) { null } catch (e: java.io.IOException) { null }

    private fun load(ch: FileChannel, at: Long, n: Int): ByteBuffer {
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) if (ch.read(b, at + b.position()) < 0) throw java.io.EOFException()
        b.flip()
        return b
    }

    private fun u16(b: ByteBuffer, i: Int) = b.getShort(i).toInt() and 0xffff
    private fun u32(b: ByteBuffer, i: Int) = b.getInt(i).toLong() and 0xffffffffL

    private fun parse(ch: FileChannel): List<ZipInfo>? {
        val len = ch.size()
        if (len < 22) return null
        val tail = minOf(len, 22L + 65535).toInt()
        val b = load(ch, len - tail, tail)
        // The end record is followed only by its own comment: checking the length avoids a match inside the comment.
        val e = (tail - 22 downTo 0).firstOrNull { b.getInt(it) == END && it + 22 + u16(b, it + 20) == tail } ?: return null
        var count = u16(b, e + 10).toLong()
        var size = u32(b, e + 12)
        var offset = u32(b, e + 16)
        var end = len - tail + e
        if (count == 0xffffL || size == 0xffffffffL || offset == 0xffffffffL) {
            val loc = if (end >= 20) load(ch, end - 20, 20) else return null
            if (loc.getInt(0) == END64_LOCATOR) {
                end = loc.getLong(8)
                val z = load(ch, end, 56)
                if (z.getInt(0) != END64) return null
                count = z.getLong(32); size = z.getLong(40); offset = z.getLong(48)
            }
        }
        if (size < 0 || size > MAX_DIRECTORY || offset < 0 || offset + size > end) return null
        // Self-extracting files have a program in front, which shifts every position by the same amount.
        val start = end - size
        val d = load(ch, start, size.toInt())
        val raws = ArrayList<Raw>()
        var p = 0
        while (p + 46 <= d.limit() && d.getInt(p) == ENTRY) {
            val flags = u16(d, p + 8)
            val nameLen = u16(d, p + 28)
            val extraLen = u16(d, p + 30)
            val name = ByteArray(nameLen).also { a -> d.position(p + 46); d.get(a) }
            var real = u32(d, p + 24)
            var unicode: String? = null
            var x = p + 46 + nameLen
            val xEnd = x + extraLen
            while (x + 4 <= xEnd) {
                val id = u16(d, x)
                val n = u16(d, x + 2)
                if (x + 4 + n > xEnd) break
                if (id == 0x0001 && real == 0xffffffffL && n >= 8) real = d.getLong(x + 4)
                if (id == 0x7075 && n > 5) {
                    val crc = java.util.zip.CRC32().apply { update(name) }.value
                    if (u32(d, x + 5) == crc) unicode = ZipNames.utf8OrNull(ByteArray(n - 5).also { a -> d.position(x + 9); d.get(a) })
                }
                x += 4 + n
            }
            raws += Raw(name, flags and 0x800 != 0, unicode, real, flags and 1 != 0)
            p = xEnd + u16(d, p + 32)
        }
        if (raws.size.toLong() != count) return null
        val decode = ZipNames.decoderFor(raws.filter { !it.utf8 && it.unicodeName == null }.map { it.bytes })
        return raws.map { r ->
            val utf = if (r.utf8) ZipNames.utf8OrNull(r.bytes) else null
            ZipInfo(r.unicodeName ?: utf ?: decode(r.bytes), utf ?: String(r.bytes, Charsets.ISO_8859_1), r.size, r.encrypted)
        }
    }
}
