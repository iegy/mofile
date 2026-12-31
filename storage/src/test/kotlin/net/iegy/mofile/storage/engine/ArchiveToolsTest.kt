package net.iegy.mofile.storage.engine

import kotlinx.coroutines.runBlocking
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.zip.ZipLimits
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Samples: RAR files from the rarfile project's own tests (ISC licence beside them), 7z files made with py7zr. */
class ArchiveToolsTest {
    private lateinit var a: File
    private lateinit var srcs: TestSources
    private lateinit var tools: ArchiveTools

    @Before fun setUp() {
        a = Files.createTempDirectory("mofile-arc").toFile()
        srcs = TestSources(mapOf("a" to a))
        tools = ArchiveTools(srcs, ZipTools(srcs))
    }
    @After fun tearDown() { a.deleteRecursively() }

    private fun sample(name: String, to: String = name): File = File(a, to).apply { ArchiveToolsTest::class.java.getResourceAsStream("/archives/$name")!!.use { i -> outputStream().use { i.copyTo(it) } } }
    private fun entry(f: File): Entry = (srcs.backend("a").stat(srcs.ref("a", f)) as StorageResult.Ok).value
    private fun list(f: File, pw: String? = null) = runBlocking { tools.list(entry(f), pw) }
    private fun extract(f: File, pw: String? = null, only: Set<String>? = null, cancelled: () -> Boolean = { false }) =
        runBlocking { tools.extract(entry(f), only, srcs.ref("a", a), "out", {}, cancelled, pw) }
    private fun files() = File(a, "out").walk().filter { it.isFile }.associate { it.relativeTo(File(a, "out")).path to it.readBytes() }

    @Test fun rarWithFoldersOldAndNew() {
        for (n in listOf("rar3-subdirs.rar", "rar5-subdirs.rar")) {
            val f = sample(n)
            assertEquals(n, 4, list(f).items.count { !it.isDir })
            assertTrue(n, extract(f).ok)
            assertEquals(n, mapOf("sub/dir1/file1.txt" to "file1\n", "sub/dir2/file2.txt" to "file2\n", "sub/with space/long fn.txt" to "long fn\n", "sub/üȵĩöḋè/file.txt" to "file\n").keys, files().keys)
            assertTrue(n, File(a, "out/sub/empty").isDirectory)
            File(a, "out").deleteRecursively()
        }
    }

    @Test fun solidRarAndOnlyTheChosenFile() {
        val f = sample("rar5-solid.rar")
        assertTrue(extract(f, only = setOf("stest2.txt")).ok)
        assertEquals(setOf("stest2.txt"), files().keys); assertEquals(2048, files().values.single().size)
    }

    @Test fun rarInPartsStartsFromWhicheverPartWasTapped() {
        for (n in listOf("rar3-vols", "rar5-vols")) {
            val parts = (1..3).map { sample("$n.part$it.rar") }
            assertEquals(n, listOf("vols/bigfile.txt", "vols/smallfile.txt"), list(parts[1]).items.map { it.path })
            for (p in parts) {
                assertTrue(n, extract(p).ok)
                assertEquals(n, listOf(205000, 2050), listOf("vols/bigfile.txt", "vols/smallfile.txt").map { files().getValue(it).size })
                File(a, "out").deleteRecursively()
            }
            assertTrue("a file after the split one", extract(parts[0], only = setOf("vols/smallfile.txt")).ok)
            assertEquals(setOf("vols/smallfile.txt"), files().keys)
            // One flipped bit in the middle part is still noticed.
            java.io.RandomAccessFile(parts[1], "rw").use { r -> r.seek(50_000); val b = r.read(); r.seek(50_000); r.write(b xor 1) }
            File(a, "out").deleteRecursively(); assertFalse(n, extract(parts[0]).ok); assertTrue(n, files().isEmpty())
            File(a, "out").deleteRecursively(); parts[1].delete()
            val r = extract(parts[0])
            assertEquals(n, ErrorCode.PART_MISSING, r.code); assertTrue("nothing half-written is left", files().isEmpty())
            File(a, "out").deleteRecursively(); parts[0].delete()
            assertEquals(n, ErrorCode.PART_MISSING, list(parts[2]).code)
            parts[2].delete()
        }
    }

    @Test fun lockedRarAsksThenOpens() {
        for (n in listOf("rar5-psw.rar", "rar5-hpsw.rar")) {
            val f = sample(n)
            assertTrue(n, list(f).locked)
            assertEquals(n, ErrorCode.PASSWORD, extract(f).code)
            assertEquals(n, ErrorCode.PASSWORD, extract(f, "wrong").code)
            assertFalse(n, File(a, "out").exists())
            assertEquals(n, 2, list(f, "password").items.size); assertFalse(list(f, "password").locked)
            assertTrue(n, extract(f, "password").ok); assertEquals(n, listOf(2048, 2048), files().values.map { it.size })
            File(a, "out").deleteRecursively()
        }
        val old = sample("rar3-comment-hpsw.rar")
        assertTrue(list(old).locked); assertEquals(2, list(old, "password").items.size); assertTrue(extract(old, "password").ok)
    }

    @Test fun aLinkOutOfTheFolderIsRefused() {
        val f = sample("rar5-evil-symlink-traversal.rar")
        assertEquals("the link points outside; the file wants to go through it", listOf(true, false), list(f).items.map { it.rejected != null })
        assertEquals(listOf("up"), extract(f).rejected)
        assertEquals("it lands in a plain folder of the same name", setOf("up/pwned.txt"), files().keys); assertTrue(File(a, "out").walk().none { Files.isSymbolicLink(it.toPath()) })
    }

    @Test fun sevenZip() {
        val big = ByteArray(1_024_000) { it.toByte() }
        for ((n, pw) in listOf("plain.7z" to null, "locked.7z" to "password", "hidden.7z" to "password")) {
            val f = sample(n)
            assertEquals(n, pw != null, list(f).locked)
            if (pw != null) { assertEquals(n, ErrorCode.PASSWORD, extract(f).code); assertEquals(n, ErrorCode.PASSWORD, extract(f, "wrong").code); assertFalse(n, File(a, "out").exists()) }
            assertEquals(n, setOf("مستندات/تقرير.txt", "big.bin"), list(f, pw).items.filter { !it.isDir }.map { it.path }.toSet())
            assertTrue(n, extract(f, pw).ok)
            assertArrayEquals(n, big, files().getValue("big.bin")); assertEquals(n, "تقرير", String(files().getValue("مستندات/تقرير.txt")))
            File(a, "out").deleteRecursively()
        }
    }

    @Test fun limitsCancelAndJunk() {
        val f = sample("plain.7z")
        assertEquals(ErrorCode.CANCELLED, extract(f, cancelled = { true }).code); assertTrue(files().isEmpty()); File(a, "out").deleteRecursively()
        val small = ArchiveTools(srcs, ZipTools(srcs), ZipLimits(maxTotalBytes = 1000))
        assertEquals(ErrorCode.TOO_LARGE, runBlocking { small.extract(entry(f), null, srcs.ref("a", a), "out", {}, { false }) }.code)
        for (n in listOf("junk.rar", "junk.7z")) {
            val j = File(a, n).apply { writeText("this is not an archive at all, not even close") }
            assertTrue(n, list(j).unsupported); assertFalse(n, list(j).locked); assertFalse(n, extract(j).ok); assertFalse(File(a, "out").exists())
        }
    }
}
