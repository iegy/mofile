package net.iegy.mofile.core.util

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Byte rules for the small text editor: only clean UTF-8 is editable, and a BOM is kept as it was. */
object TextEdit {
    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /** (text, hadBom), or null when the bytes are not plain UTF-8 text (NUL bytes or invalid sequences). */
    fun decode(bytes: ByteArray): Pair<String, Boolean>? {
        val bom = bytes.size >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]
        val start = if (bom) 3 else 0
        for (i in start until bytes.size) if (bytes[i] == 0.toByte()) return null
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            dec.decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString() to bom
        } catch (e: CharacterCodingException) {
            null
        }
    }

    fun encode(text: String, bom: Boolean): ByteArray {
        val body = text.toByteArray(Charsets.UTF_8)
        return if (bom) BOM + body else body
    }
}
