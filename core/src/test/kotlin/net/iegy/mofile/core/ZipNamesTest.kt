package net.iegy.mofile.core

import net.iegy.mofile.core.zip.ZipNames
import org.junit.Assert.assertEquals
import org.junit.Test

class ZipNamesTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun arabicDosNames() {
        val names = listOf(hex("a2e7a9efa9209fe9aceca92e747874"), hex("adeda9a1209fe9e39f9ee9a1"))
        assertEquals(listOf("تقرير الشهر.txt", "صورة العائلة"), names.map(ZipNames.decoderFor(names)))
    }

    @Test fun utf8WithoutTheMarkAndWesternNames() {
        val utf = listOf("تقرير.txt".toByteArray())
        assertEquals("تقرير.txt", ZipNames.decoderFor(utf)(utf[0]))
        val cafe = listOf(hex("63616682")) // CP437
        assertEquals("caf\u00e9", ZipNames.decoderFor(cafe)(cafe[0]))
    }
}
