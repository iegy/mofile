package net.iegy.mofile.core.search

import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.util.Units

/**
 * Small, tested, rule-based interpreter for Egyptian Arabic, MSA and English phrases.
 * Unknown words stay as name terms. Text between quotes is a literal name search.
 * It never infers content and never creates an operation.
 */
object QueryParser {

    private val typeWords: Map<String, Category> = buildMap {
        listOf("صور", "صوره", "الصور", "صورة", "photo", "photos", "image", "images", "pics", "pictures").forEach { put(norm(it), Category.IMAGE) }
        listOf("فيديو", "فيديوهات", "الفيديوهات", "الفيديو", "فديو", "فيديوات", "video", "videos", "vedio", "vedios", "movies").forEach { put(norm(it), Category.VIDEO) }
        listOf("صوت", "صوتيات", "اغاني", "أغاني", "اغنيه", "موسيقى", "مزيكا", "تسجيل", "تسجيلات", "ريكورد", "audio", "music", "songs", "recordings").forEach { put(norm(it), Category.AUDIO) }
        listOf("مستندات", "مستند", "مستندات", "وثائق", "documents", "docs", "document").forEach { put(norm(it), Category.DOCUMENT) }
        listOf("مضغوط", "مضغوطات", "مضغوطه", "ارشيف", "أرشيف", "archives", "archive", "compressed").forEach { put(norm(it), Category.ARCHIVE) }
        listOf("تطبيقات", "برامج", "apk", "apks").forEach { put(norm(it), Category.APK) }
    }

    private val prefixes = listOf("وال", "بال", "ال")
    private val suffixes = listOf("هم", "كم", "نا", "ها", "ي", "ك", "ه")

    /**
     * The kind of file a word asks for, also with "my/our/the" attached (صوري، فيديوهاتنا، بالصور) or one letter
     * wrong, missing or swapped (فديوهات، vedio). Files that really have the word in their name are still found first.
     */
    internal fun typeOf(word: String): Category? {
        typeWords[word]?.let { return it }
        val stem = prefixes.firstOrNull { word.startsWith(it) && word.length - it.length >= 3 }?.let { word.removePrefix(it) } ?: word
        typeWords[stem]?.let { return it }
        for (s in suffixes) if (stem.endsWith(s) && stem.length - s.length >= 3) typeWords[stem.removeSuffix(s)]?.let { return it }
        // Short words are one letter away from too many others to guess.
        if (stem.length < 5) return null
        return typeWords.entries.firstOrNull { it.key.length >= 5 && oneTypoApart(stem, it.key) }?.value
    }

    private fun oneTypoApart(a: String, b: String): Boolean {
        val (s, l) = if (a.length <= b.length) a to b else b to a
        if (l.length - s.length > 1) return false
        val i = s.indices.firstOrNull { s[it] != l[it] } ?: return true
        if (s.length < l.length) return s.substring(i) == l.substring(i + 1)
        if (s.substring(i + 1) == l.substring(i + 1)) return true
        return i + 1 < s.length && s[i] == l[i + 1] && s[i + 1] == l[i] && s.substring(i + 2) == l.substring(i + 2)
    }

    private val extensionWords = setOf("pdf", "zip", "docx", "doc", "xlsx", "pptx", "txt", "srt", "mp3", "mp4", "jpg", "jpeg", "png", "apk", "mkv", "m4a", "wav", "csv", "rar", "7z", "epub", "heic", "webp", "gif")

    private val fillers = setOf(
        "ملفات", "ملف", "اللي", "الي", "في", "فى", "بتاع", "بتاعه", "بتاعت", "كل", "عن", "على", "علي", "و",
        "اتعدلت", "اتعدل", "معدله", "المعدله", "المعدلة", "متعدله", "اتعملت", "حديثه", "جديده",
        "files", "file", "the", "of", "in", "from", "all", "modified", "edited", "changed", "my", "and", "with",
    ).map { norm(it) }.toSet()

    private val destructive = setOf("احذف", "امسح", "حذف", "مسح", "شيل", "delete", "remove", "erase", "wipe").map { norm(it) }.toSet()

    private val whatsapp = setOf("واتساب", "واتس", "الواتساب", "الواتس", "whatsapp", "wa").map { norm(it) }.toSet()
    private val telegram = setOf("تليجرام", "تلجرام", "telegram").map { norm(it) }.toSet()
    private val downloads = setOf("تنزيلات", "التنزيلات", "داونلود", "downloads", "download").map { norm(it) }.toSet()
    private val camera = setOf("كاميرا", "الكاميرا", "camera", "dcim").map { norm(it) }.toSet()

    private val greaterWords = setOf("اكبر", "أكبر", "فوق", "اكتر", "أكثر", "larger", "bigger", "greater", "over", "above", "more", ">").map { norm(it) }.toSet()
    private val lessWords = setOf("اصغر", "أصغر", "اقل", "أقل", "تحت", "smaller", "less", "under", "below", "<").map { norm(it) }.toSet()
    private val bigWords = setOf("كبيره", "الكبيره", "كبير", "large", "big", "huge").map { norm(it) }.toSet()
    private val oldWords = setOf("قديمه", "القديمه", "قديم", "old", "older").map { norm(it) }.toSet()

    const val DEFAULT_LARGE_BYTES = 500L * Units.MB
    const val DEFAULT_OLD_DAYS = 90

    private fun norm(s: String) = ArabicNormalizer.normalize(s)

    private data class Unit(val bytes: Long)

    private fun unitOf(w: String): Long? = when (norm(w)) {
        "بايت", "b", "byte", "bytes" -> 1L
        "كيلو", "ك", "kb", "k", "كيلوبايت" -> Units.KB
        "ميجا", "ميجه", "ميغا", "ميجابايت", "ميغابايت", "م", "mb", "m", "مب", "ميج", "ميجات" -> Units.MB
        "جيجا", "جيجه", "غيغا", "جيجابايت", "جيج", "gb", "g", "جب" -> Units.GB
        "تيرا", "tb" -> 1000L * Units.GB
        else -> null
    }

    private val numberWithUnit = Regex("^(\\d+(?:[.,]\\d+)?)([a-zA-Z\\u0600-\\u06FF]+)$")

    fun parse(text: String): ParsedQuery {
        val raw = text
        val chips = mutableListOf<Chip>()
        var destructiveSeen = false

        // 1) Literal phrases between quotes: “...”, "...", «...».
        var rest = ArabicNormalizer.asciiDigits(text)
        val literal = Regex("[\"“”«»](.+?)[\"“”«»]")
        literal.findAll(rest).forEach { m -> m.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let { chips += Chip.Literal(it) } }
        rest = literal.replace(rest, " ")

        rest = rest.replace(">", " > ").replace("<", " < ")
        val tokens = rest.split(Regex("[\\s،,؛;]+")).filter { it.isNotBlank() }
        val n = tokens.map { norm(it) }
        var i = 0
        fun peek(k: Int) = n.getOrNull(i + k)

        while (i < n.size) {
            val t = n[i]
            // size comparisons: "اكبر من 500 ميجا", "larger than 1gb", "> 500mb"
            if (t in greaterWords || t in lessWords) {
                val op = if (t in greaterWords) SizeOp.GREATER else SizeOp.LESS
                var j = i + 1
                if (n.getOrNull(j) in setOf("من", "than", "عن", "ما")) j++
                val parsed = parseSize(n, j)
                if (parsed != null) {
                    chips += Chip.Size(op, parsed.first)
                    i = parsed.second
                    continue
                }
            }
            when {
                t in destructive -> { destructiveSeen = true; i++; continue }
                t == "امبارح" || t == "امس" || t == "البارح" || t == "yesterday" -> { chips += Chip.Date(RelativeDate.YESTERDAY); i++; continue }
                t == "النهارده" || t == "النهارده" || t == "اليوم" || t == "النهاردا" || t == "today" -> { chips += Chip.Date(RelativeDate.TODAY); i++; continue }
                (t == "اخر" || t == "last" || t == "past") && peek(1) != null -> {
                    val num = peek(1)!!.toIntOrNull()
                    val unitIdx = if (num != null) 2 else 1
                    val u = peek(unitIdx)
                    val days = when (u) {
                        "يوم", "ايام", "days", "day" -> (num ?: 1)
                        "اسبوع", "اسابيع", "week", "weeks", "اسبوعين" -> (num ?: if (u == "اسبوعين") 2 else 1) * 7
                        "شهر", "شهور", "month", "months" -> (num ?: 1) * 30
                        else -> null
                    }
                    if (days != null && days in 1..3650) {
                        chips += Chip.Date(RelativeDate.LAST_N_DAYS, days)
                        i += unitIdx + 1
                        continue
                    }
                }
                (t == "الاسبوع" || t == "اسبوع" || t == "this" && peek(1) == "week") && (peek(1) in setOf("ده", "دا", "هذا", "الحالي", "week")) -> {
                    chips += Chip.Date(RelativeDate.THIS_WEEK); i += 2; continue
                }
                t == "هذا" && peek(1) == "الاسبوع" -> { chips += Chip.Date(RelativeDate.THIS_WEEK); i += 2; continue }
                (t == "الشهر" || t == "this" && peek(1) == "month") && (peek(1) in setOf("ده", "دا", "هذا", "الحالي", "month")) -> {
                    chips += Chip.Date(RelativeDate.THIS_MONTH); i += 2; continue
                }
                t == "هذا" && peek(1) == "الشهر" -> { chips += Chip.Date(RelativeDate.THIS_MONTH); i += 2; continue }
                t in bigWords -> { chips += Chip.Size(SizeOp.GREATER, DEFAULT_LARGE_BYTES); i++; continue }
                t in oldWords -> { chips += Chip.Date(RelativeDate.OLDER_THAN_N_DAYS, DEFAULT_OLD_DAYS); i++; continue }
                t in typeWords -> { chips += Chip.Type(typeWords.getValue(t)); i++; continue }
                t in extensionWords || (t.startsWith(".") && t.drop(1) in extensionWords) -> { chips += Chip.Extension(t.removePrefix(".")); i++; continue }
                t in whatsapp -> { chips += Chip.PathHint("whatsapp"); i++; continue }
                t in telegram -> { chips += Chip.PathHint("telegram"); i++; continue }
                t in downloads -> { chips += Chip.PathHint("download"); i++; continue }
                t in camera -> { chips += Chip.PathHint("dcim"); i++; continue }
                t in fillers -> { i++; continue }
                typeOf(t) != null -> { chips += Chip.Type(typeOf(t)!!); i++; continue }
            }
            chips += Chip.Name(t)
            i++
        }
        // Quotes already ask for an exact name, so there the words add nothing.
        return ParsedQuery(raw, chips.distinct(), destructiveSeen, if (chips.any { it is Chip.Literal }) emptyList() else n)
    }

    /** Parses "500 ميجا", "500mb", "1.5 جيجا" starting at index j. Returns (bytes, nextIndex). */
    private fun parseSize(n: List<String>, j: Int): Pair<Long, Int>? {
        val tok = n.getOrNull(j) ?: return null
        numberWithUnit.matchEntire(tok)?.let { m ->
            val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            val unit = unitOf(m.groupValues[2]) ?: return null
            return toBytes(num, unit)?.let { it to j + 1 }
        }
        val num = tok.replace(',', '.').toDoubleOrNull() ?: return null
        val unit = n.getOrNull(j + 1)?.let { unitOf(it) }
        return if (unit != null) toBytes(num, unit)?.let { it to j + 2 } else toBytes(num, Units.MB)?.let { it to j + 1 }
    }

    private fun toBytes(num: Double, unit: Long): Long? {
        if (num < 0 || num.isNaN()) return null
        val v = num * unit
        if (v >= Long.MAX_VALUE.toDouble()) return null
        return Math.round(v)
    }
}
