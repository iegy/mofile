package net.iegy.mofile.core.zip

import net.iegy.mofile.core.util.Units

data class ZipLimits(
    val maxEntries: Int = 100_000,
    val maxDepth: Int = 32,
    val maxTotalBytes: Long = 4L * Units.GIB,
)

sealed interface ZipPathCheck {
    /** Safe relative path segments inside the destination. */
    data class Ok(val segments: List<String>, val isDirectory: Boolean) : ZipPathCheck
    data class Rejected(val reason: String) : ZipPathCheck
}

/** Zip-slip and ambiguity guard (spec §5, [17]). Applied to every entry before any write. */
object ZipGuard {
    fun check(entryName: String, limits: ZipLimits = ZipLimits()): ZipPathCheck {
        if (entryName.isEmpty()) return ZipPathCheck.Rejected("empty")
        if (entryName.indexOf('\u0000') >= 0) return ZipPathCheck.Rejected("nul")
        if (entryName.contains('\\')) return ZipPathCheck.Rejected("backslash")
        if (entryName.startsWith("/")) return ZipPathCheck.Rejected("absolute")
        if (Regex("^[A-Za-z]:").containsMatchIn(entryName)) return ZipPathCheck.Rejected("drive")
        val isDir = entryName.endsWith("/")
        val parts = entryName.trimEnd('/').split('/')
        if (parts.any { it.isEmpty() }) return ZipPathCheck.Rejected("empty_segment")
        if (parts.any { it == ".." }) return ZipPathCheck.Rejected("traversal")
        val clean = parts.filter { it != "." }
        if (clean.isEmpty()) return ZipPathCheck.Rejected("empty")
        if (clean.size > limits.maxDepth) return ZipPathCheck.Rejected("too_deep")
        if (clean.any { seg -> seg.any { it.code < 0x20 } || seg.toByteArray().size > 255 }) return ZipPathCheck.Rejected("bad_name")
        return ZipPathCheck.Ok(clean, isDir)
    }

    /** Final containment check on resolved canonical paths (belt and braces). */
    fun isInside(destCanonical: String, outputCanonical: String): Boolean {
        val d = destCanonical.trimEnd('/') + "/"
        return outputCanonical.startsWith(d)
    }
}

/** Running budget while extracting: counts entries and actually-streamed bytes, not header claims. */
class ZipBudget(private val limits: ZipLimits = ZipLimits()) {
    var entries = 0
        private set
    var bytes = 0L
        private set

    fun onEntry(): Boolean = ++entries <= limits.maxEntries
    fun onBytes(n: Long): Boolean {
        bytes += n
        return bytes <= limits.maxTotalBytes
    }
}
