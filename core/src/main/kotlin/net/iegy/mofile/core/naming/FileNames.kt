package net.iegy.mofile.core.naming

import java.util.Locale

enum class Category { FOLDER, IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER }

object FileNames {
    private val compoundExtensions = setOf("tar.gz", "tar.bz2", "tar.xz", "tar.zst")
    private val forbidden = charArrayOf('/', '\u0000')
    private val windowsForbidden = charArrayOf('\\', ':', '*', '?', '"', '<', '>', '|')
    const val MAX_NAME_BYTES = 255

    /** Splits "report.final.pdf" into ("report.final", "pdf"). Hidden files like ".nomedia" have no extension. */
    fun split(name: String): Pair<String, String?> {
        val lower = name.lowercase(Locale.ROOT)
        for (c in compoundExtensions) {
            if (lower.endsWith(".$c") && name.length > c.length + 1) {
                return name.substring(0, name.length - c.length - 1) to name.substring(name.length - c.length)
            }
        }
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name to null
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    fun extension(name: String): String? = split(name).second?.lowercase(Locale.ROOT)

    /** Returns null when valid, otherwise a reason key. */
    fun validate(name: String, strictPortable: Boolean = false): String? {
        if (name.isBlank()) return "empty"
        if (name == "." || name == "..") return "reserved"
        if (name.any { it in forbidden }) return "forbidden_char"
        if (strictPortable && name.any { it in windowsForbidden }) return "forbidden_char"
        if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return "too_long"
        if (name.trim() != name && name.endsWith(" ")) return "trailing_space"
        return null
    }

    /**
     * "Keep both": numbering before the extension, e.g. "song.mp3" -> "song (1).mp3".
     * If the name already ends in " (n)" the counter continues from n+1.
     */
    fun keepBothName(name: String, maxAttempts: Int = 10_000, exists: (String) -> Boolean): String? {
        if (!exists(name)) return name
        val (base, ext) = split(name)
        val m = Regex("^(.*) \\((\\d{1,6})\\)$").find(base)
        val stem = m?.groupValues?.get(1) ?: base
        var n = (m?.groupValues?.get(2)?.toIntOrNull() ?: 0) + 1
        repeat(maxAttempts) {
            val candidate = if (ext == null) "$stem ($n)" else "$stem ($n).$ext"
            if (!exists(candidate)) return candidate
            n++
        }
        return null
    }

    fun category(name: String, mime: String?, isDirectory: Boolean): Category {
        if (isDirectory) return Category.FOLDER
        val m = mime?.lowercase(Locale.ROOT)
        val ext = extension(name)
        return when {
            m != null && m.startsWith("image/") -> Category.IMAGE
            m != null && m.startsWith("video/") -> Category.VIDEO
            m != null && m.startsWith("audio/") -> Category.AUDIO
            m == "application/vnd.android.package-archive" || ext == "apk" -> Category.APK
            ext != null && ext in archiveExt -> Category.ARCHIVE
            m != null && m in archiveMime -> Category.ARCHIVE
            ext != null && ext in imageExt -> Category.IMAGE
            ext != null && ext in videoExt -> Category.VIDEO
            ext != null && ext in audioExt -> Category.AUDIO
            ext != null && ext in docExt -> Category.DOCUMENT
            m != null && (m.startsWith("text/") || m in docMime) -> Category.DOCUMENT
            else -> Category.OTHER
        }
    }

    /** MIME guessed from extension only; used when the provider gives none. */
    fun guessMime(name: String): String? = extension(name)?.let { mimeByExt[it] }

    /**
     * True when the visible extension disagrees with the real type reported by the provider
     * (e.g. "photo.jpg.apk" or "invoice.pdf" with mime image/png). Used to show the real extension separately.
     */
    fun misleadingExtension(name: String, mime: String?): Boolean {
        if (mime == null || mime == "application/octet-stream") return false
        val guessed = guessMime(name) ?: return false
        return !guessed.equals(mime, ignoreCase = true) &&
            guessed.substringBefore('/') != mime.substringBefore('/')
    }

    val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "dng")
    val videoExt = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v", "ts")
    val audioExt = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "3ga")
    val docExt = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "md", "rtf", "csv", "srt", "vtt", "ass", "epub", "json", "xml", "html", "htm")
    val archiveExt = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tar.gz", "tar.bz2", "tar.xz", "tar.zst")
    private val archiveMime = setOf("application/zip", "application/x-zip-compressed", "application/x-7z-compressed", "application/x-rar-compressed", "application/vnd.rar", "application/gzip", "application/x-tar")
    private val docMime = setOf("application/pdf", "application/msword", "application/rtf", "application/json")

    private val mimeByExt = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
        "webp" to "image/webp", "heic" to "image/heic", "bmp" to "image/bmp",
        "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "3gp" to "video/3gpp", "mov" to "video/quicktime",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "opus" to "audio/opus",
        "wav" to "audio/wav", "flac" to "audio/flac", "amr" to "audio/amr",
        "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv",
        "srt" to "application/x-subrip", "json" to "application/json", "xml" to "text/xml", "html" to "text/html",
        "zip" to "application/zip", "apk" to "application/vnd.android.package-archive",
        "doc" to "application/msword", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )
}

/** Natural order: "file2" < "file10"; Arabic-Indic digits count as digits. Case-insensitive, stable tie-break. */
object NaturalOrder : Comparator<String> {
    private fun digitValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in '٠'..'٩' -> c - '٠'
        in '۰'..'۹' -> c - '۰'
        else -> -1
    }

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (digitValue(ca) >= 0 && digitValue(cb) >= 0) {
                val si = i
                val sj = j
                while (i < a.length && digitValue(a[i]) >= 0) i++
                while (j < b.length && digitValue(b[j]) >= 0) j++
                // Compare the two numbers without allocating (this runs for every pair while sorting a folder).
                var za = si
                while (za < i && digitValue(a[za]) == 0) za++
                var zb = sj
                while (zb < j && digitValue(b[zb]) == 0) zb++
                val la = i - za
                val lb = j - zb
                if (la != lb) return la - lb
                for (k in 0 until la) {
                    val d = digitValue(a[za + k]) - digitValue(b[zb + k])
                    if (d != 0) return d
                }
            } else {
                // All supported digit scripts must sort on the same side of letters, including
                // when only one name starts with a number. Otherwise comparisons form cycles.
                val x = if (digitValue(ca) >= 0) '0' else ca.lowercaseChar()
                val y = if (digitValue(cb) >= 0) '0' else cb.lowercaseChar()
                if (x != y) return x.compareTo(y)
                i++
                j++
            }
        }
        val r = (a.length - i) - (b.length - j)
        return if (r != 0) r else a.compareTo(b)
    }
}
