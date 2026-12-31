package net.iegy.mofile.storage.engine

import kotlinx.coroutines.runBlocking
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipToolsTest {
    private lateinit var base: File
    private lateinit var a: File
    private lateinit var srcs: TestSources
    private lateinit var zip: ZipTools

    @Before fun setUp() {
        base = Files.createTempDirectory("mofile-zip").toFile()
        a = File(base, "A").apply { mkdirs() }
        srcs = TestSources(mapOf("a" to a))
        zip = ZipTools(srcs)
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun entry(f: File): Entry = (srcs.backend("a").stat(srcs.ref("a", f)) as StorageResult.Ok).value
    private fun make(name: String, cs: Charset, vararg files: Pair<String, String>): File = File(a, name).also { f ->
        ZipOutputStream(FileOutputStream(f), cs).use { z ->
            for ((n, t) in files) { z.putNextEntry(ZipEntry(n).apply { time = 1_600_000_000_000L }); z.write(t.toByteArray()); z.closeEntry() }
        }
    }
    private fun extract(f: File, only: Set<String>? = null) = runBlocking { zip.extract(entry(f), only, srcs.ref("a", a), "out", {}, { false }) }

    private val arabic = arrayOf("مستندات/تقرير الشهر.txt" to "one", "مستندات/صورة العائلة.txt" to "two")

    @Test fun oldWindowsArabicNamesAreReadAndExtracted() {
        for (cs in listOf("windows-1256", "x-IBM720").filter { Charset.isSupported(it) }) {
            val f = make("old.zip", Charset.forName(cs), *arabic)
            val l = runBlocking { zip.list(entry(f)) }
            assertFalse(l.unsupported)
            assertEquals(arabic.map { it.first }, l.items.map { it.path })
            assertTrue(extract(f).ok)
            assertEquals("two", File(a, "out/مستندات/صورة العائلة.txt").readText())
            File(a, "out").deleteRecursively()
        }
    }

    @Test fun modernArabicNamesAndDatesSurvive() {
        val f = make("new.zip", Charsets.UTF_8, *arabic)
        assertEquals(arabic.map { it.first }, runBlocking { zip.list(entry(f)) }.items.map { it.path })
        val r = extract(f, setOf(arabic[0].first))
        assertEquals(1, r.written)
        assertEquals(1_600_000_000_000L, File(a, "out/" + arabic[0].first).lastModified())
    }

    @Test fun listingDoesNotReadTheContents() {
        val f = make("x.zip", Charsets.UTF_8, "a.txt" to "a")
        var reads = 0
        srcs.backend("a").onRead = { reads++ }
        assertEquals(1, runBlocking { zip.list(entry(f)) }.items.size)
        assertEquals(0, reads)
    }

    @Test fun extractingManyFilesDoesNotListTheFolderForEachOne() {
        val f = make("many.zip", Charsets.UTF_8, *(1..400).map { "p/$it.txt" to "$it" }.toTypedArray())
        srcs.backend("a").lists = 0
        assertEquals(400, extract(f).written)
        assertTrue("listed ${srcs.backend("a").lists}", srcs.backend("a").lists <= 3)
    }

    @Test fun namesThatDifferOnlyInCaseAreBothKept() {
        val f = make("case.zip", Charsets.UTF_8, "D/a.txt" to "1", "d/A.txt" to "2")
        assertEquals(2, extract(f).written)
        assertEquals(setOf("1", "2"), File(a, "out/D").listFiles()!!.map { it.readText() }.toSet())
    }

    @Test fun passwordProtectedArchiveIsRefusedBeforeWriting() {
        val f = make("p.zip", Charsets.UTF_8, "a.txt" to "a")
        val b = f.readBytes()
        val central = (0 until b.size - 4).first { b[it] == 0x50.toByte() && b[it + 1] == 0x4b.toByte() && b[it + 2] == 1.toByte() && b[it + 3] == 2.toByte() }
        b[central + 8] = (b[central + 8].toInt() or 1).toByte()
        f.writeBytes(b)
        assertTrue(runBlocking { zip.list(entry(f)) }.unsupported)
        assertEquals(ErrorCode.UNAVAILABLE, extract(f).code)
        assertFalse(File(a, "out").exists())
    }

    @Test fun notEnoughSpaceIsRefusedBeforeWriting() {
        val f = make("s.zip", Charsets.UTF_8, "a.txt" to "12345678")
        srcs.backend("a").apply { freeOverride = true; free = 3 }
        assertEquals(ErrorCode.NO_SPACE, extract(f).code)
        assertFalse(File(a, "out").exists())
    }

    @Test fun damagedOrEmptyFileIsReportedNotCrashed() {
        for (bytes in listOf(ByteArray(0), ByteArray(500) { 7 }, make("t.zip", Charsets.UTF_8, "a.txt" to "a").readBytes().dropLast(10).toByteArray())) {
            val f = File(a, "bad.zip").apply { writeBytes(bytes) }
            runBlocking { zip.list(entry(f)) }
        }
        val e = make("empty.zip", Charsets.UTF_8)
        assertEquals(0, runBlocking { zip.list(entry(e)) }.items.size)
    }

    @Test fun archiveNameTakenWhilePackingIsNotLostUnderAHiddenName() {
        val f = File(a, "a.txt").apply { writeText("a") }
        srcs.backend("a").beforeRename = { n -> File(a, n).writeText("other") }
        val r = runBlocking { zip.create(listOf(srcs.ref("a", f)), srcs.ref("a", a), "pack.zip", {}, { false }) }
        assertTrue(r.ok)
        assertEquals("pack (1).zip", r.result!!.name)
        assertTrue(a.list()!!.none { it.startsWith(".mofile") })
    }

    @Test fun zippingAFolderIntoItselfLeavesTheNewArchiveOut() {
        val d = File(a, "d").apply { mkdirs() }; File(d, "x.txt").writeText("x")
        val r = runBlocking { zip.create(listOf(srcs.ref("a", d)), srcs.ref("a", d), "me.zip", {}, { false }) }
        assertTrue(r.ok)
        assertEquals(listOf("d", "d/x.txt"), runBlocking { zip.list(r.result!!) }.items.map { it.path })
    }
}
