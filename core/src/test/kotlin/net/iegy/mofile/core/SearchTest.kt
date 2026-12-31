package net.iegy.mofile.core

import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.search.ArabicNormalizer
import net.iegy.mofile.core.search.Chip
import net.iegy.mofile.core.search.MatchRank
import net.iegy.mofile.core.search.QueryParser
import net.iegy.mofile.core.search.RelativeDate
import net.iegy.mofile.core.search.SearchCandidate
import net.iegy.mofile.core.search.SearchEngine
import net.iegy.mofile.core.search.SizeOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class SearchTest {
    private val cairo = ZoneId.of("Africa/Cairo")

    private fun cand(name: String, size: Long? = 10, modified: Long? = 0, mime: String? = null, path: String = "/x") =
        SearchCandidate(name, name, ArabicNormalizer.normalize(name), "$path/$name", mime, size, modified, false)

    @Test fun t13_arabicVariantsMatchAndKeepOriginalNames() {
        val names = listOf("أحمد.txt", "احمد.txt", "أَحْمَد.txt", "محمد.txt")
        val q = QueryParser.parse("احمد")
        val res = SearchEngine.search(names.map { cand(it) }.asSequence(), q, Instant.EPOCH, cairo)
        assertEquals(setOf("أحمد.txt", "احمد.txt", "أَحْمَد.txt"), res.map { it.name }.toSet())
        // original names untouched
        assertTrue(res.any { it.name == "أَحْمَد.txt" })
    }

    @Test fun anOlderExactNameComesBeforeNewerLooseOnes() {
        val ordered = sequenceOf(cand("xreport.pdf", modified = 3), cand("report.pdf", modified = 2))
        assertEquals(listOf("report.pdf", "xreport.pdf"), SearchEngine.search(ordered, QueryParser.parse("report"), Instant.EPOCH, cairo).map { it.name })
    }

    @Test fun t13_digitsUnified() {
        assertEquals(ArabicNormalizer.normalize("فاتورة ٥٠٠"), ArabicNormalizer.normalize("فاتوره 500"))
        val q = QueryParser.parse("٥٠٠")
        assertEquals(listOf(Chip.Name("500")), q.chips)
    }

    @Test fun rankingExactPrefixContains() {
        val c = listOf(cand("xreport.pdf", modified = 3), cand("report final.pdf", modified = 2), cand("report.pdf", modified = 1))
        val res = SearchEngine.search(c.asSequence(), QueryParser.parse("report"), Instant.EPOCH, cairo)
        assertEquals(listOf("report.pdf", "report final.pdf", "xreport.pdf"), res.map { it.name })
        assertEquals(MatchRank.EXACT, SearchEngine.rank("report.pdf", listOf("report")))
    }

    @Test fun t13_sizeBoundaryIsStrictlyGreaterInDecimalBytes() {
        val q = QueryParser.parse("فيديوهات أكبر من ٥٠٠ ميجا")
        assertTrue(Chip.Type(Category.VIDEO) in q.chips)
        assertTrue(Chip.Size(SizeOp.GREATER, 500_000_000L) in q.chips)
        val exact = cand("a.mp4", size = 500_000_000L, mime = "video/mp4")
        val over = cand("b.mp4", size = 500_000_001L, mime = "video/mp4")
        val unknown = cand("c.mp4", size = null, mime = "video/mp4")
        val res = SearchEngine.search(sequenceOf(exact, over, unknown), q, Instant.EPOCH, cairo)
        assertEquals(listOf("b.mp4"), res.map { it.name })
    }

    @Test fun englishSize() {
        val q = QueryParser.parse("videos larger than 1.5gb")
        assertTrue(Chip.Size(SizeOp.GREATER, 1_500_000_000L) in q.chips)
    }

    @Test fun invoicesPdf() {
        val q = QueryParser.parse("فواتير PDF")
        assertEquals(listOf(Chip.Name("فواتير"), Chip.Extension("pdf")), q.chips)
        val res = SearchEngine.search(sequenceOf(cand("فواتير نوفمبر.pdf"), cand("فواتير.docx"), cand("رسالة.pdf")), q, Instant.EPOCH, cairo)
        assertEquals(listOf("فواتير نوفمبر.pdf"), res.map { it.name })
    }

    @Test fun deleteVerbNeverBecomesAnAction() {
        val q = QueryParser.parse("احذف الفيديوهات")
        assertTrue(q.ignoredDestructiveVerb)
        assertEquals(listOf<Chip>(Chip.Type(Category.VIDEO)), q.chips)
    }

    @Test fun whatsappIsPathHintOnly() {
        val q = QueryParser.parse("صور واتساب")
        assertTrue(Chip.PathHint("whatsapp") in q.chips)
        val inWa = cand("IMG-1.jpg", mime = "image/jpeg", path = "/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images")
        val elsewhere = cand("IMG-2.jpg", mime = "image/jpeg", path = "/DCIM/Camera")
        assertEquals(listOf("IMG-1.jpg"), SearchEngine.search(sequenceOf(inWa, elsewhere), q, Instant.EPOCH, cairo).map { it.name })
    }

    @Test fun literalQuoted() {
        val q = QueryParser.parse("\"فاتورة 12\"")
        assertEquals(listOf<Chip>(Chip.Literal("فاتورة 12")), q.chips)
        assertNull(SearchEngine.matches(cand("فاتوره 12.pdf"), q, Instant.EPOCH, cairo))
        assertTrue(SearchEngine.matches(cand("فاتورة 12.pdf"), q, Instant.EPOCH, cairo) != null)
    }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = cairo) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant()

    @Test fun t14_yesterdayAtMidnightBoundaries() {
        val q = QueryParser.parse("صور امبارح")
        assertTrue(Chip.Date(RelativeDate.YESTERDAY) in q.chips)
        val now = at(2026, 12, 14, 0, 0) // exactly local midnight
        val r = SearchEngine.range(RelativeDate.YESTERDAY, 0, now, cairo)
        assertEquals(at(2026, 12, 13, 0, 0).toEpochMilli(), r.fromInclusive)
        assertEquals(at(2026, 12, 14, 0, 0).toEpochMilli(), r.toExclusive)
        val justBefore = at(2026, 12, 13, 23, 59).toEpochMilli()
        val atMidnight = at(2026, 12, 14, 0, 0).toEpochMilli()
        val img = { m: Long -> cand("a.jpg", mime = "image/jpeg", modified = m) }
        assertTrue(SearchEngine.matches(img(justBefore), q, now, cairo) != null)
        assertNull(SearchEngine.matches(img(atMidnight), q, now, cairo))
    }

    @Test fun t14_dstTransitionDayLength() {
        // Egypt DST ends late October 2026 (clocks go back). Yesterday spans 25 hours then.
        val zone = cairo
        val rules = zone.rules
        val trans = rules.nextTransition(Instant.parse("2026-10-01T00:00:00Z"))
        if (trans != null) {
            val dayAfter = trans.instant.atZone(zone).toLocalDate().plusDays(1)
            val now = dayAfter.atTime(10, 0).atZone(zone).toInstant()
            val r = SearchEngine.range(RelativeDate.YESTERDAY, 0, now, zone)
            val hours = (r.toExclusive!! - r.fromInclusive!!) / 3_600_000L
            assertTrue("hours=$hours", hours == 23L || hours == 24L || hours == 25L)
            assertEquals(dayAfter.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), r.fromInclusive)
        }
    }

    @Test fun t14_savedFilterReevaluatedOnAnotherDay() {
        val q = QueryParser.parse("ملفات اتعدّلت النهارده")
        assertEquals(listOf<Chip>(Chip.Date(RelativeDate.TODAY)), q.chips)
        val f = cand("x.txt", modified = at(2026, 12, 14, 9, 0).toEpochMilli())
        assertTrue(SearchEngine.matches(f, q, at(2026, 12, 14, 20, 0), cairo) != null)
        assertNull(SearchEngine.matches(f, q, at(2026, 12, 15, 8, 0), cairo))
    }

    @Test fun lastSevenDaysIncludesToday() {
        val q = QueryParser.parse("PDF آخر ٧ أيام")
        assertTrue(Chip.Date(RelativeDate.LAST_N_DAYS, 7) in q.chips)
        val now = at(2026, 12, 14, 12, 0)
        val r = SearchEngine.range(RelativeDate.LAST_N_DAYS, 7, now, cairo)
        assertEquals(at(2026, 12, 8, 0, 0).toEpochMilli(), r.fromInclusive)
        assertFalse(SearchEngine.matches(cand("a.pdf", modified = at(2026, 12, 7, 23, 0).toEpochMilli()), q, now, cairo) != null)
    }

    @Test fun zoneChangeShiftsDayBoundary() {
        val now = Instant.parse("2026-12-14T01:00:00Z")
        val tokyo = SearchEngine.range(RelativeDate.TODAY, 0, now, ZoneId.of("Asia/Tokyo"))
        val ny = SearchEngine.range(RelativeDate.TODAY, 0, now, ZoneId.of("America/New_York"))
        assertTrue(tokyo.fromInclusive != ny.fromInclusive)
    }

    // ---- build 4

    private fun find(text: String, vararg c: SearchCandidate) = SearchEngine.search(c.asSequence(), QueryParser.parse(text), Instant.EPOCH, cairo).map { it.name }

    @Test fun filterWordsStillFindFilesWithThatName() {
        assertEquals(listOf("camera list.txt"), find("camera", cand("camera list.txt"), cand("notes.txt")))
        assertEquals(listOf("صور الفرح.zip", "IMG_1.jpg"), find("صور", cand("IMG_1.jpg"), cand("صور الفرح.zip"), cand("x.pdf")))
        assertEquals(listOf("my file.txt"), find("my", cand("my file.txt"), cand("other.txt")))
        assertEquals(listOf("delete me.txt"), find("delete", cand("delete me.txt"), cand("a.txt")))
    }

    @Test fun foldersComeUpByNameButNotForPureFilters() {
        val dir = cand("صور", modified = 0).copy(isDirectory = true)
        assertEquals(listOf("صور"), find("صور", dir))
        assertEquals(emptyList<String>(), find("النهارده", dir))
    }

    @Test fun removingAChipLeavesOnlyTheOtherChips() {
        val q = QueryParser.parse("صور واتساب").without(Chip.PathHint("whatsapp"))
        assertEquals(1, SearchEngine.search(sequenceOf(cand("a.jpg"), cand("صور واتساب.txt")), q, Instant.EPOCH, cairo).size)
    }

    @Test fun aCategoryShowsEveryFileOfItsKindAndNothingElse() {
        val many = (1..2000).map { cand("$it.jpg") } + cand("images.zip")
        assertEquals(2000, SearchEngine.search(many.asSequence(), SearchEngine.categoryQuery(Category.IMAGE), Instant.EPOCH, cairo).size)
    }

    @Test fun prefilterNeverDropsAMatch() {
        for (t in listOf("camera", "my", "صور فرح", "فواتير pdf", "\"فاتورة 12\"", "delete")) {
            val q = QueryParser.parse(t)
            val names = listOf("camera.txt", "my.txt", "صور فرح.zip", "فواتير.pdf", "فاتورة 12.pdf", "delete.txt", "فرح.jpg")
            val pre = SearchEngine.prefilter(q)
            for (n in names.map { cand(it) }) if (SearchEngine.matches(n, q, Instant.EPOCH, cairo) != null) assertTrue("$t / ${n.name}", pre == null || pre in n.searchKey)
        }
    }
}
