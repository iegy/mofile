package net.iegy.mofile.core

import net.iegy.mofile.core.util.TextEdit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextEditTest {
    @Test fun keepsArabicTextAndLineEndingsExactly() {
        val original = "سطر أول\r\nsecond line\n\tثالث"
        val bytes = original.toByteArray(Charsets.UTF_8)
        val (text, bom) = TextEdit.decode(bytes)!!
        assertEquals(original, text)
        assertEquals(false, bom)
        assertArrayEquals(bytes, TextEdit.encode(text, bom))
    }

    @Test fun keepsAByteOrderMark() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hi".toByteArray()
        val (text, bom) = TextEdit.decode(bytes)!!
        assertEquals("hi", text)
        assertEquals(true, bom)
        assertArrayEquals(bytes, TextEdit.encode(text, true))
    }

    @Test fun refusesBinaryAndBrokenUtf8() {
        assertNull(TextEdit.decode(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x14)))
        assertNull(TextEdit.decode(byteArrayOf(0x61, 0xC3.toByte(), 0x28)))
        assertNull(TextEdit.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x61, 0x00)))
    }

    @Test fun emptyFileIsEditable() {
        assertEquals("" to false, TextEdit.decode(ByteArray(0)))
    }
}
