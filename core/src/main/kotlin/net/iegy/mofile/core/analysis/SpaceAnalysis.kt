package net.iegy.mofile.core.analysis

import net.iegy.mofile.core.util.safeAdd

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
    /** Folder usage is attributed to every ancestor path so that "largest folders" is inclusive. */
    fun report(
        files: List<ScanFile>,
        now: Long,
        oldDays: Int = 90,
        largeBytes: Long = 500_000_000L,
        top: Int = 20,
    ): SpaceReport {
        val folder = HashMap<String, LongArray>() // bytes, files, unknown
        for (f in files) {
            var p = f.parentPath.trimEnd('/')
            val seen = HashSet<String>()
            while (true) {
                if (!seen.add(p)) break
                val a = folder.getOrPut(p) { LongArray(3) }
                if (f.size != null) a[0] = safeAdd(a[0], f.size) else a[2]++
                a[1]++
                val i = p.lastIndexOf('/')
                if (i <= 0) break
                p = p.substring(0, i)
            }
        }
        val cutoff = now - oldDays * 86_400_000L
        return SpaceReport(
            scannedFiles = files.size,
            knownBytes = files.fold(0L) { acc, f -> safeAdd(acc, f.size ?: 0) },
            unknownSizeFiles = files.count { it.size == null },
            largestFiles = files.filter { it.size != null }.sortedByDescending { it.size }.take(top),
            largestFolders = folder.map { (k, v) -> FolderUsage(k, v[0], v[1].toInt(), v[2].toInt()) }.sortedByDescending { it.bytes }.take(top),
            oldDownloads = files.filter { f ->
                f.parentPath.lowercase().contains("download") && f.modified != null && f.modified < cutoff
            }.sortedBy { it.modified },
            largeFiles = files.filter { (it.size ?: 0) > largeBytes }.sortedByDescending { it.size },
        )
    }
}
