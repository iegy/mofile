package net.iegy.mofile.core.analysis

import net.iegy.mofile.core.util.safeAdd
import java.util.PriorityQueue

data class ScanFile(val key: String, val parentPath: String, val name: String, val size: Long?, val modified: Long?)

data class FolderUsage(val path: String, val bytes: Long, val files: Int, val unknownSizes: Int)

data class SpaceReport(
    val scannedFiles: Int,
    val knownBytes: Long,
    val unknownSizeFiles: Int,
    val largestFiles: List<ScanFile>,
    val largestFolders: List<FolderUsage>,
    val oldDownloads: List<ScanFile>,
    val largeFiles: List<ScanFile>,
)

object SpaceAnalysis {
    /** Keep only the displayed leaders while streaming the index, even on a phone with 300k files. */
    private class Leaders<T>(val limit: Int, val order: Comparator<T>) {
        private val heap = PriorityQueue(order.reversed())
        fun add(value: T) {
            if (limit <= 0) return
            if (heap.size == limit) {
                if (order.compare(value, heap.peek()) >= 0) return
                heap.poll()
            }
            heap.add(value)
        }
        fun sorted() = heap.sortedWith(order)
    }

    /** Each file contributes once to the total and once to each enclosing folder. */
    fun report(
        files: Iterable<ScanFile>,
        now: Long,
        oldDays: Int = 90,
        largeBytes: Long = 500_000_000L,
        top: Int = 20,
    ): SpaceReport {
        val folder = HashMap<String, LongArray>()
        val largest = Leaders(top, compareByDescending<ScanFile> { it.size }.thenBy { it.key })
        val downloads = Leaders(top, compareBy<ScanFile> { it.modified }.thenBy { it.key })
        val cutoff = now - oldDays * 86_400_000L
        var count = 0
        var unknown = 0
        var total = 0L
        for (f in files) {
            count++
            if (f.size == null) unknown++ else {
                total = safeAdd(total, f.size)
                largest.add(f)
            }
            if (f.modified != null && f.modified < cutoff && f.parentPath.contains("download", ignoreCase = true)) {
                downloads.add(f)
            }
            var path = f.parentPath.trimEnd('/')
            while (true) {
                val a = folder.getOrPut(path) { LongArray(3) }
                if (f.size != null) a[0] = safeAdd(a[0], f.size) else a[2]++
                a[1]++
                val i = path.lastIndexOf('/')
                if (i <= 0) break
                path = path.substring(0, i)
            }
        }
        val folders = Leaders(top, compareByDescending<FolderUsage> { it.bytes }.thenBy { it.path })
        folder.forEach { (path, a) -> folders.add(FolderUsage(path, a[0], a[1].toInt(), a[2].toInt())) }
        val biggest = largest.sorted()
        return SpaceReport(count, total, unknown, biggest, folders.sorted(), downloads.sorted(),
            biggest.filter { (it.size ?: 0) >= largeBytes })
    }
}
