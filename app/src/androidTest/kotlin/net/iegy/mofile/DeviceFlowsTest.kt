package net.iegy.mofile

import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.iegy.mofile.DeviceSupport.c
import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.Entry
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ConflictPolicy
import net.iegy.mofile.core.ops.OpKind
import net.iegy.mofile.storage.engine.Blocker
import net.iegy.mofile.storage.engine.ItemProblem
import net.iegy.mofile.storage.engine.RestoreOutcome
import net.iegy.mofile.storage.engine.TrashOutcome
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Acceptance scenarios run on a real Android filesystem through the app's own container (Room, engine, trash).
 * Full flavor only, because a test cannot answer the folder picker that the scoped flavor relies on.
 * Everything happens inside a fresh MoFileDeviceTest-* folder that is deleted afterwards.
 */
@RunWith(AndroidJUnit4::class)
class DeviceFlowsTest {
    private lateinit var root: File
    private lateinit var src: Source

    @Before fun setUp() = runBlocking {
        assumeTrue("full flavor only", BuildConfig.FULL_ACCESS)
        DeviceSupport.grantAllFiles()
        root = File(Environment.getExternalStorageDirectory(), "MoFileDeviceTest-" + System.nanoTime()).apply { mkdirs() }
        src = requireNotNull(c.sources.ensureLocalRoot(root.absolutePath, "DeviceTest")) { "all-files access not granted" }
        c.basket.clear()
    }

    @After fun tearDown() = runBlocking {
        if (::src.isInitialized) { c.basket.clear(); c.sources.remove(src.id) }
        if (::root.isInitialized) root.deleteRecursively()
        Unit
    }

    private fun file(path: String, bytes: ByteArray): File = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun file(path: String, text: String) = file(path, text.toByteArray())
    private fun ref(f: File) = NodeRef(src.id, f.absolutePath)
    private suspend fun entry(f: File): Entry = (c.actions.stat(ref(f)) as StorageResult.Ok).value
    private fun allFiles(): List<File> = root.walkTopDown().filter { it.isFile }.toList()

    @Test fun concurrentRegistrationAndRecursiveIndexCleanup() = runBlocking {
        val nested = File(root, "folder_%").apply { mkdirs() }
        val registrations = List(12) {
            async(Dispatchers.IO) { requireNotNull(c.sources.ensureLocalRoot(nested.path, "nested")) }
        }.awaitAll()
        val child = registrations.first()
        try {
            assertEquals(1, c.db.sources().all().count { it.grant == nested.path })
            assertEquals(setOf(child.id), registrations.map { it.id }.toSet())
            val first = file("folder_%/sub/one.txt", "hello")
            val sibling = file("folder_X/sub/two.txt", "hello")
            c.indexer.scan(src.id, force = true)
            withTimeout(15_000) { c.indexer.state.first { it[src.id]?.complete == true } }
            c.indexer.scan(child.id, force = true)
            withTimeout(15_000) { c.indexer.state.first { it[child.id]?.complete == true } }
            val view = c.spaceTools.report(listOf(child.id, src.id), 30, 100)
            assertEquals(2, view.report.scannedFiles)
            assertEquals(10L, view.report.knownBytes)
            assertEquals(2, c.spaceTools.duplicates(view).single().members.size)
            val trashed = c.trash.trash(listOf(ref(nested))).single()
            assertEquals(TrashOutcome.TRASHED, trashed.outcome)
            c.indexer.refreshFolder(src.rootRef)
            assertEquals(null, c.db.index().one(ref(first).key()))
            assertTrue(c.db.index().one(ref(sibling).key()) != null)
            assertEquals(RestoreOutcome.RESTORED, c.trash.restore(trashed.recordId!!).outcome)
            c.indexer.refreshFolder(src.rootRef)
            withTimeout(15_000) { c.indexer.state.first { it[src.id]?.complete == true && c.db.index().one(ref(first).key()) != null } }
            assertEquals(2, c.spaceTools.report(listOf(src.id), 30, 100).report.scannedFiles)
        } finally {
            c.sources.remove(child.id)
        }
    }

    /** T03: four items from three folders, one added twice, survive as four references and copy no bytes. */
    @Test fun t03_basketHoldsFourReferencesOnly() = runBlocking {
        val a1 = file("A/one.jpg", ByteArray(2048) { 1 })
        val a2 = file("A/two.pdf", "pdf")
        val b = file("B/three.mp3", ByteArray(4096) { 3 })
        val d = file("C/four.txt", "four")
        val before = allFiles().size
        val first = c.basket.add(listOf(entry(a1), entry(a2), entry(b), entry(d)))
        val again = c.basket.add(listOf(entry(a2)))
        assertEquals(4, first.added)
        assertEquals(0, again.added)
        assertEquals(1, again.duplicates)
        assertEquals(4, c.basket.items.first().size)
        assertEquals(4, c.basket.executable().size)
        assertEquals("the basket must not create files", before, allFiles().size)
    }

    @Test fun copyFromThreeFoldersMatchesBytes() = runBlocking {
        val files = listOf(
            file("A/one.bin", ByteArray(300_000) { (it % 251).toByte() }),
            file("A/two.txt", "second"),
            file("B/three.bin", ByteArray(70_000) { (it % 13).toByte() }),
            file("C/four.txt", "fourth"),
        )
        val dest = File(root, "Dest").apply { mkdirs() }
        val report = c.engine.preflight(OpKind.COPY, files.map { ref(it) }, ref(dest))
        assertTrue(report.blockers.isEmpty())
        val op = c.engine.enqueue(report, ConflictPolicy.KEEP_BOTH, verifyFull = true)
        assertEquals(BatchOutcome.DONE, c.engine.run(op).outcome)
        files.forEach { f ->
            assertArrayEquals(f.name, f.readBytes(), File(dest, f.name).readBytes())
            assertTrue("copy keeps the original", f.exists())
        }
        assertFalse("no temporary files left", dest.listFiles()!!.any { it.name.startsWith(".mofile") })
    }

    /** T04: a folder cannot be copied into its own child; nothing is written. */
    @Test fun t04_copyIntoOwnChildIsRefused() = runBlocking {
        file("A/sub/x.txt", "x")
        val a = File(root, "A")
        val before = allFiles().size
        val report = c.engine.preflight(OpKind.COPY, listOf(ref(a)), ref(File(a, "sub")))
        assertEquals(ItemProblem.INSIDE_SELF, report.items.single().problem)
        assertTrue(Blocker.NOTHING_TO_DO in report.blockers)
        assertEquals(before, allFiles().size)
    }

    /** T05: same name, different content at the destination keeps both under a unique name. */
    @Test fun t05_conflictKeepsBoth() = runBlocking {
        val s = file("A/report.pdf", "new content")
        file("Dest/report.pdf", "existing content")
        val report = c.engine.preflight(OpKind.COPY, listOf(ref(s)), ref(File(root, "Dest")))
        val op = c.engine.enqueue(report, ConflictPolicy.KEEP_BOTH)
        assertEquals(BatchOutcome.DONE, c.engine.run(op).outcome)
        assertEquals("existing content", File(root, "Dest/report.pdf").readText())
        assertEquals("new content", File(root, "Dest/report (1).pdf").readText())
    }

    @Test fun moveRemovesSourceOnlyAfterCopy() = runBlocking {
        val s = file("A/move-me.bin", ByteArray(123_456) { 7 })
        val dest = File(root, "B").apply { mkdirs() }
        val report = c.engine.preflight(OpKind.MOVE, listOf(ref(s)), ref(dest))
        val op = c.engine.enqueue(report, ConflictPolicy.KEEP_BOTH, verifyFull = true)
        assertEquals(BatchOutcome.DONE, c.engine.run(op).outcome)
        assertFalse(s.exists())
        assertEquals(123_456L, File(dest, "move-me.bin").length())
    }

    /** T10: restore after the original folder is gone asks for a destination and keeps both files there. */
    @Test fun t10_restoreToChosenFolderKeepsBoth() = runBlocking {
        val f = file("Docs/report.pdf", "original")
        val trashed = c.trash.trash(listOf(ref(f))).single()
        assertEquals(TrashOutcome.TRASHED, trashed.outcome)
        assertFalse(f.exists())
        File(root, "Docs").deleteRecursively()
        val id = trashed.recordId!!
        assertEquals(RestoreOutcome.NEEDS_DESTINATION, c.trash.restore(id).outcome)
        val alt = file("Alt/report.pdf", "other")
        val res = c.trash.restore(id, ref(alt.parentFile!!))
        assertEquals(RestoreOutcome.RESTORED, res.outcome)
        assertEquals("other", alt.readText())
        assertEquals("original", File(alt.parentFile, res.finalName!!).readText())
        assertTrue(res.finalName != "report.pdf")
    }

    /** Restore still works after the app forgets its in-memory state (records come from Room and sidecars). */
    @Test fun trashSurvivesReconcile() = runBlocking {
        val f = file("Keep/notes.txt", "notes")
        val id = c.trash.trash(listOf(ref(f))).single().recordId!!
        c.trash.reconcile()
        assertEquals(RestoreOutcome.RESTORED, c.trash.restore(id).outcome)
        assertEquals("notes", f.readText())
    }

    // ---- build 4

    /** On the real shared storage, not a temp folder: the date must survive Android's storage layer too. */
    @Test fun copyAndZipKeepDatesOnSharedStorage() = runBlocking {
        val old = 1_600_000_000_000L
        val f = file("A/photo.bin", ByteArray(50_000) { 4 }).apply { setLastModified(old) }
        val dest = File(root, "B").apply { mkdirs() }
        val report = c.engine.preflight(OpKind.COPY, listOf(ref(f)), ref(dest))
        assertEquals(BatchOutcome.DONE, c.engine.run(c.engine.enqueue(report, ConflictPolicy.KEEP_BOTH)).outcome)
        assertEquals(old, File(dest, "photo.bin").lastModified())
        val zip = c.zipTools.create(listOf(ref(f)), ref(dest), "p.zip", {}, { false })
        val out = c.zipTools.extract(zip.result!!, null, ref(dest), "out", {}, { false })
        assertTrue(out.ok)
        assertEquals(old, File(dest, "out/photo.bin").lastModified())
    }

    /** Copying many small files must grow with their number, not with its square. */
    @Test fun copyingManyFilesStaysQuick() = runBlocking {
        fun run(n: Int): Long {
            repeat(n) { file("S$n/f$it.txt", "x$it") }
            val dest = File(root, "D$n").apply { mkdirs() }
            val report = runBlocking { c.engine.preflight(OpKind.COPY, File(root, "S$n").listFiles()!!.map { ref(it) }, ref(dest)) }
            val t0 = System.nanoTime()
            runBlocking { assertEquals(BatchOutcome.DONE, c.engine.run(c.engine.enqueue(report, ConflictPolicy.KEEP_BOTH)).outcome) }
            assertEquals(n, dest.list()!!.size)
            return (System.nanoTime() - t0) / 1_000_000
        }
        val small = run(200)
        val big = run(1000)
        android.util.Log.i("RealFlows", "copy 200 files: $small ms, 1000 files: $big ms")
        assertTrue("200 files $small ms, 1000 files $big ms", big < small * 12)
    }

    /** Old Arabic Windows archives (code page 1256) list and extract with their real names on Android itself. */
    @Test fun oldArabicZipOnAndroid() = runBlocking {
        val name = "\u062A\u0642\u0631\u064A\u0631 \u0627\u0644\u0634\u0647\u0631.txt"
        val z = File(root, "old.zip")
        java.util.zip.ZipOutputStream(z.outputStream(), java.nio.charset.Charset.forName("windows-1256")).use {
            it.putNextEntry(java.util.zip.ZipEntry(name)); it.write(65); it.closeEntry()
        }
        assertEquals(listOf(name), c.zipTools.list(entry(z)).items.map { it.path })
        assertTrue(c.zipTools.extract(entry(z), null, ref(root), "out", {}, { false }).ok)
        assertEquals("A", File(root, "out/$name").readText())
    }

    /** Throws if the permission is missing from the manifest, which is what stopped APK files from opening. */
    @Test fun fullEditionMayAskToInstallApps() {
        DeviceSupport.app.packageManager.canRequestPackageInstalls()
    }
}
