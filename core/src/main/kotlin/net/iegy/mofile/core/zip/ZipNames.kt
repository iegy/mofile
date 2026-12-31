package net.iegy.mofile.core.zip

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * Names in ZIP files made by older Windows programs are stored in the PC's own code page, with nothing in the file
 * saying which. Arabic Windows wrote CP720 (Explorer, WinRAR, 7-Zip) or Windows-1256. The tables are kept here
 * because Android doesn't promise to ship either charset.
 */
object ZipNames {
    private const val CP720 =
        "\u0080\u0081\u00E9\u00E2\u0084\u00E0\u0086\u00E7\u00EA\u00EB\u00E8\u00EF\u00EE\u008D\u008E\u008F\u0090\u0651\u0652\u00F4\u00A4\u0640\u00FB\u00F9\u0621\u0622\u0623\u0624\u00A3\u0625\u0626\u0627" +
        "\u0628\u0629\u062A\u062B\u062C\u062D\u062E\u062F\u0630\u0631\u0632\u0633\u0634\u0635\u00AB\u00BB\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255D\u255C\u255B\u2510" +
        "\u2514\u2534\u252C\u251C\u2500\u253C\u255E\u255F\u255A\u2554\u2569\u2566\u2560\u2550\u256C\u2567\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256B\u256A\u2518\u250C\u2588\u2584\u258C\u2590\u2580" +
        "\u0636\u0637\u0638\u0639\u063A\u0641\u00B5\u0642\u0643\u0644\u0645\u0646\u0647\u0648\u0649\u064A\u2261\u064B\u064C\u064D\u064E\u064F\u0650\u2248\u00B0\u2219\u00B7\u221A\u207F\u00B2\u25A0\u00A0"
    private const val CP1256 =
        "\u20AC\u067E\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0679\u2039\u0152\u0686\u0698\u0688\u06AF\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u06A9\u2122\u0691\u203A\u0153\u200C\u200D\u06BA" +
        "\u00A0\u060C\u00A2\u00A3\u00A4\u00A5\u00A6\u00A7\u00A8\u00A9\u06BE\u00AB\u00AC\u00AD\u00AE\u00AF\u00B0\u00B1\u00B2\u00B3\u00B4\u00B5\u00B6\u00B7\u00B8\u00B9\u061B\u00BB\u00BC\u00BD\u00BE\u061F" +
        "\u06C1\u0621\u0622\u0623\u0624\u0625\u0626\u0627\u0628\u0629\u062A\u062B\u062C\u062D\u062E\u062F\u0630\u0631\u0632\u0633\u0634\u0635\u0636\u00D7\u0637\u0638\u0639\u063A\u0640\u0641\u0642\u0643" +
        "\u00E0\u0644\u00E2\u0645\u0646\u0647\u0648\u00E7\u00E8\u00E9\u00EA\u00EB\u0649\u064A\u00EE\u00EF\u064B\u064C\u064D\u064E\u00F4\u064F\u0650\u00F7\u0651\u00F9\u0652\u00FB\u00FC\u200E\u200F\u06D2"
    private const val CP437 =
        "\u00C7\u00FC\u00E9\u00E2\u00E4\u00E0\u00E5\u00E7\u00EA\u00EB\u00E8\u00EF\u00EE\u00EC\u00C4\u00C5\u00C9\u00E6\u00C6\u00F4\u00F6\u00F2\u00FB\u00F9\u00FF\u00D6\u00DC\u00A2\u00A3\u00A5\u20A7\u0192" +
        "\u00E1\u00ED\u00F3\u00FA\u00F1\u00D1\u00AA\u00BA\u00BF\u2310\u00AC\u00BD\u00BC\u00A1\u00AB\u00BB\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255D\u255C\u255B\u2510" +
        "\u2514\u2534\u252C\u251C\u2500\u253C\u255E\u255F\u255A\u2554\u2569\u2566\u2560\u2550\u256C\u2567\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256B\u256A\u2518\u250C\u2588\u2584\u258C\u2590\u2580" +
        "\u03B1\u00DF\u0393\u03C0\u03A3\u03C3\u00B5\u03C4\u03A6\u0398\u03A9\u03B4\u221E\u03C6\u03B5\u2229\u2261\u00B1\u2265\u2264\u2320\u2321\u00F7\u2248\u00B0\u2219\u00B7\u221A\u207F\u00B2\u25A0\u00A0"

    fun utf8OrNull(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) { null }

    private fun decode(b: ByteArray, table: String): String {
        val sb = StringBuilder(b.size)
        for (x in b) { val v = x.toInt() and 0xff; sb.append(if (v < 128) v.toChar() else table[v - 128]) }
        return sb.toString()
    }

    /** Text from older Arabic Windows programs. */
    fun fromCp1256(b: ByteArray): String = decode(b, CP1256)

    /** Share of the non-ASCII characters that are Arabic letters or marks. */
    private fun arabicShare(names: List<ByteArray>, table: String): Double {
        var arabic = 0
        var all = 0
        for (n in names) for (ch in decode(n, table)) if (ch.code >= 128) {
            all++
            if (ch in '\u0621'..'\u0652' || ch == '\u060C' || ch == '\u061F') arabic++
        }
        return if (all == 0) 0.0 else arabic.toDouble() / all
    }

    /** Picks one reading for all names of an archive that carry no UTF-8 mark: a single short name is easy to misjudge. */
    fun decoderFor(names: List<ByteArray>): (ByteArray) -> String {
        if (names.all { utf8OrNull(it) != null }) return { utf8OrNull(it) ?: decode(it, CP437) }
        val dos = arabicShare(names, CP720)
        val win = arabicShare(names, CP1256)
        val table = if (maxOf(dos, win) < 0.7) CP437 else if (win >= dos) CP1256 else CP720
        return { decode(it, table) }
    }
}
