package net.iegy.mofile.storage.engine

/** Minimal flat JSON (string / number / boolean / null values) for the trash sidecar files. */
object MiniJson {
    fun write(map: Map<String, Any?>): String = map.entries.joinToString(",", "{", "}") { (k, v) ->
        quote(k) + ":" + when (v) {
            null -> "null"
            is Number, is Boolean -> v.toString()
            else -> quote(v.toString())
        }
    }

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    /** Returns null on any malformed input (sidecars are untrusted). */
    fun read(text: String): Map<String, Any?>? {
        var i = 0
        val s = text.trim()
        val out = LinkedHashMap<String, Any?>()
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun str(): String? {
            if (i >= s.length || s[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) return null
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) return null
                                sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: return null); i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }
        ws(); if (i >= s.length || s[i] != '{') return null; i++
        ws(); if (i < s.length && s[i] == '}') return out
        while (i < s.length) {
            ws(); val k = str() ?: return null
            ws(); if (i >= s.length || s[i] != ':') return null; i++; ws()
            val v: Any? = when {
                i < s.length && s[i] == '"' -> str() ?: return null
                s.startsWith("null", i) -> { i += 4; null }
                s.startsWith("true", i) -> { i += 4; true }
                s.startsWith("false", i) -> { i += 5; false }
                else -> {
                    val st = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '-' || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+')) i++
                    s.substring(st, i).toLongOrNull() ?: s.substring(st, i).toDoubleOrNull() ?: return null
                }
            }
            out[k] = v
            ws()
            if (i < s.length && s[i] == ',') { i++; continue }
            if (i < s.length && s[i] == '}') return out
            return null
        }
        return null
    }
}
