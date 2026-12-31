package net.iegy.mofile.core.media

import net.iegy.mofile.core.zip.ZipNames

/** Reads text whatever program wrote it: UTF-8, UTF-16 with its mark, or the old Arabic Windows code page. */
object TextDecoding {
    fun decode(b: ByteArray): String {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
        if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (at(0) == 0xFF && at(1) == 0xFE) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (at(0) == 0xFE && at(1) == 0xFF) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        // A preview can stop in the middle of a letter, which takes up to four bytes.
        for (cut in 0..minOf(3, b.size)) ZipNames.utf8OrNull(b.copyOf(b.size - cut))?.let { return it }
        return ZipNames.fromCp1256(b)
    }
}
