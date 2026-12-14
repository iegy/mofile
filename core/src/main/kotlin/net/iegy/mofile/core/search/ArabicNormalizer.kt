package net.iegy.mofile.core.search

import java.text.Normalizer
import java.util.Locale

/**
 * Builds a *search key* from a display name. The real name is never changed and the key is never an identity.
 * NFC, strip tashkeel and tatweel, unify alef forms, alef maqsura/ya, ta marbuta/ha, Arabic-Indic digits,
 * Latin case.
 */
object ArabicNormalizer {
    fun normalize(input: String): String {
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
        val sb = StringBuilder(nfc.length)
        for (ch in nfc) {
            when (ch) {
                in 'ً'..'ٟ', 'ٰ', 'ۖ', 'ۗ', 'ۘ', 'ۙ', 'ۚ', 'ۛ', 'ۜ',
                '۟', '۠', 'ۡ', 'ۢ', 'ۣ', 'ۤ', 'ۧ', 'ۨ', '۪', '۫',
                '۬', 'ۭ' -> Unit // tashkeel / Quranic marks
                'ـ' -> Unit // tatweel
                '‌', '‍', '‎', '‏', '⁦', '⁧', '⁨', '⁩', '‪', '‫',
                '‬', '‭', '‮', '﻿' -> Unit // bidi / joiners
                'آ', 'أ', 'إ', 'ٱ', 'ٲ', 'ٳ' -> sb.append('ا')
                'ى' -> sb.append('ي') // alef maqsura -> ya
                'ة' -> sb.append('ه') // ta marbuta -> ha
                'ی' -> sb.append('ي') // farsi ya
                'ک' -> sb.append('ك') // keheh -> kaf
                in '٠'..'٩' -> sb.append('0' + (ch - '٠'))
                in '۰'..'۹' -> sb.append('0' + (ch - '۰'))
                else -> sb.append(ch)
            }
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    /** Converts Arabic-Indic digits only (for number parsing). */
    fun asciiDigits(s: String): String = buildString(s.length) {
        for (ch in s) append(
            when (ch) {
                in '٠'..'٩' -> '0' + (ch - '٠')
                in '۰'..'۹' -> '0' + (ch - '۰')
                '٫' -> '.' // Arabic decimal separator
                '،' -> ',' // Arabic comma
                else -> ch
            }
        )
    }
}
