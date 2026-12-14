package net.iegy.mofile.core.util

/** Overflow-safe sum; saturates at Long.MAX_VALUE instead of wrapping. */
fun safeAdd(a: Long, b: Long): Long {
    val r = a + b
    return if (((a xor r) and (b xor r)) < 0) Long.MAX_VALUE else r
}

/** Sum of known sizes; returns null when any size is unknown (we never show 0 for "unknown"). */
fun sumKnown(sizes: Iterable<Long?>): Long? {
    var total = 0L
    for (s in sizes) {
        if (s == null) return null
        total = safeAdd(total, s)
    }
    return total
}

object Units {
    const val KB = 1_000L
    const val MB = 1_000_000L
    const val GB = 1_000_000_000L
    const val KIB = 1024L
    const val MIB = 1024L * 1024L
    const val GIB = 1024L * 1024L * 1024L
}
