package net.iegy.mofile.core

import net.iegy.mofile.core.media.Cue
import net.iegy.mofile.core.media.Subtitles
import net.iegy.mofile.core.media.TextDecoding
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.search.Chip
import net.iegy.mofile.core.search.QueryParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.Charset

class MediaTextTest {
    @Test fun wordsPeopleReallyType() {
        fun type(s: String) = (QueryParser.parse(s).chips.singleOrNull() as? Chip.Type)?.category
        for (w in listOf("فديوهات", "فيديوهاتي", "فيدوهات", "الفديوهات", "فيديوهاتنا", "vedio", "vidoes")) assertEquals(w, Category.VIDEO, type(w))
        for (w in listOf("صوري", "صورنا", "الصوره", "بالصور", "imges")) assertEquals(w, Category.IMAGE, type(w))
        assertEquals(Category.AUDIO, type("اغانينا"))
        for (w in listOf("سوري", "تقرير", "رشيد", "monet", "invoice", "محمد", "صورني")) assertNull(w, type(w))
    }

    @Test fun textFromOldWindowsAndModernPrograms() {
        val s = "السلام عليكم"
        for (b in listOf(s.toByteArray(), s.toByteArray(Charset.forName("windows-1256")), byteArrayOf(-1, -2) + s.toByteArray(Charsets.UTF_16LE), byteArrayOf(-17, -69, -65) + s.toByteArray()))
            assertEquals(s, TextDecoding.decode(b))
        assertEquals("السلام عليك", TextDecoding.decode(s.toByteArray().dropLast(1).toByteArray())) // cut inside a letter
        assertEquals("", TextDecoding.decode(ByteArray(0)))
    }

    @Test fun subtitles() {
        val srt = "1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>أهلا</i>\r\nبيك\r\n\r\n2\r\nbroken --> x\r\nno\r\n\r\n3\r\n01:00:00,000 --> 01:00:02,5\r\n{\\an8}آخر\r\n"
        assertEquals(listOf(Cue(1500, 3000, "أهلا\nبيك"), Cue(3_600_000, 3_602_500, "آخر")), Subtitles.parse(srt))
        assertEquals(listOf(Cue(1000, 2000, "a"), Cue(2000, 3000, "b")), Subtitles.parse("WEBVTT\n\n00:01.000 --> 00:02.000 line:0\na\n2\n00:02.000 --> 00:03.000\nb"))
        val cues = Subtitles.parse(srt)
        assertNull(Subtitles.at(cues, 1499)); assertEquals("أهلا\nبيك", Subtitles.at(cues, 1500)); assertNull(Subtitles.at(cues, 3000))
    }

    @Test fun subtitleFileForAVideo() {
        assertEquals("Film.srt", Subtitles.fileFor("film.mp4", listOf("Film.ar.srt", "Film.srt", "film.txt")))
        assertEquals("film.ar.srt", Subtitles.fileFor("film.mp4", listOf("film.en.srt", "film.ar.srt", "film2.srt")))
        assertNull(Subtitles.fileFor("film.mp4", listOf("film2.srt")))
    }
}
