package net.iegy.mofile.storage.engine

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ConflictPolicy
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.OpKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
class OperationEngineTest {
    private lateinit var base: File
    private lateinit var a: File
    private lateinit var b: File
    private lateinit var c: File
    private lateinit var d: File
    private lateinit var srcs: TestSources
    private lateinit var dao: FakeOps
    private lateinit var engine: OperationEngine

    @Before fun setUp() {
        base = Files.createTempDirectory("mofile-engine").toFile()
        a = File(base, "A").apply { mkdirs() }
        b = File(base, "B").apply { mkdirs() }
        c = File(base, "C").apply { mkdirs() }
        d = File(base, "D").apply { mkdirs() }
        srcs = TestSources(mapOf("a" to a, "b" to b, "c" to c, "d" to d))
        dao = FakeOps()
        engine = OperationEngine(srcs, dao, FakeDest())
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    private fun write(f: File, size: Int, seed: Int = 1): File {
        f.parentFile.mkdirs()
        f.writeBytes(ByteArray(size) { ((it * 31 + seed) % 251).toByte() })
        return f
    }
    private fun names(dir: File) = dir.list()!!.sorted()
    private fun noTemps(dir: File) = dir.walkTopDown().none { it.name.startsWith(OperationEngine.TEMP_PREFIX) }

    private fun copy(kind: OpKind, files: List<Pair<String, File>>, destId: String, dest: File, policy: ConflictPolicy = ConflictPolicy.KEEP_BOTH, verify: Boolean = false) = runBlocking {
        val report = engine.preflight(kind, files.map { srcs.ref(it.first, it.second) }, srcs.ref(destId, dest))
        val id = engine.enqueue(report, policy, verifyFull = verify)
        report to engine.run(id)
    }

    @Test fun sameFileThroughTwoSourcesMakesOnlyOneCopy() = runBlocking {
        val folder = File(a, "nested").apply { mkdir() }
        val src = write(File(folder, "one.bin"), 20)
        val sources = TestSources(mapOf("outer" to a, "inner" to folder, "dest" to d))
        val ops = OperationEngine(sources, dao, FakeDest())
        val plan = ops.preflight(OpKind.COPY, listOf(sources.ref("outer", src), sources.ref("inner", src)), sources.ref("dest", d))
        assertEquals(20L, plan.totalBytes)
        assertEquals(1, plan.fileCount)
        ops.run(ops.enqueue(plan, ConflictPolicy.KEEP_BOTH))
        assertEquals(listOf("one.bin"), names(d))
    }

    @Test fun changedBytesWithSameSizeAndTimestampAreKept() {
        val src = write(File(a, "one.bin"), 20)
        val stamp = src.lastModified()
        engine.crashPoint = { step, _ ->
            if (step == "before-source-delete") {
                write(src, 20, 99)
                src.setLastModified(stamp)
            }
            false
        }
        copy(OpKind.MOVE, listOf("a" to src), "d", d)
        assertTrue(src.exists())
        assertEquals(ItemState.COPIED_SOURCE_REMAINS.name, dao.itemsMap.values.single().state)
    }

    @Test fun losingDestinationAfterCommitPreservesOriginal() {
        val src = write(File(a, "one.bin"), 20)
        engine.crashPoint = { step, _ ->
            if (step == "before-source-delete") File(d, src.name).delete()
            false
        }
        copy(OpKind.MOVE, listOf("a" to src), "d", d)
        assertTrue(src.exists())
        assertEquals(ItemState.COPIED_SOURCE_REMAINS.name, dao.itemsMap.values.single().state)
    }

    @Test fun copiesFourFilesFromThreeSourcesWithIdenticalContent() {
        val rec = write(File(a, "Recorder/talk.m4a"), 300_000, 1)
        val p1 = write(File(b, "DCIM/p1.jpg"), 120_000, 2)
        val p2 = write(File(b, "DCIM/p2.jpg"), 130_000, 3)
        val sub = write(File(c, "Download/subs.srt"), 2_000, 4)
        val proj = File(d, "Project").apply { mkdirs() }
        val (report, res) = copy(OpKind.COPY, listOf("a" to rec, "b" to p1, "b" to p2, "c" to sub), "d", proj, verify = true)
        assertEquals(4, report.fileCount)
        assertEquals(300_000L + 120_000 + 130_000 + 2_000, report.totalBytes)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(listOf("p1.jpg", "p2.jpg", "subs.srt", "talk.m4a"), names(proj))
        for (f in listOf(rec, p1, p2, sub)) assertEquals(sha(f), sha(File(proj, f.name)))
        assertTrue(rec.exists() && sub.exists()) // copy keeps sources
        assertTrue(noTemps(proj))
    }

    @Test fun keepBothNeverTruncatesExisting_T05() {
        val src = write(File(a, "song.mp3"), 5000, 7)
        val proj = File(d, "P").apply { mkdirs() }
        val existing = write(File(proj, "song.mp3"), 3000, 9)
        val before = sha(existing)
        val (report, res) = copy(OpKind.COPY, listOf("a" to src), "d", proj)
        assertEquals("song.mp3", report.conflicts.single().conflictWith)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(before, sha(existing))
        assertEquals(sha(src), sha(File(proj, "song (1).mp3")))
        val item = dao.itemsMap.values.single()
        assertEquals("song (1).mp3", item.finalName)
    }

    @Test fun skipPolicyLeavesBothUntouched() {
        val src = write(File(a, "x.txt"), 10, 1)
        val proj = File(d, "P").apply { mkdirs() }
        val existing = write(File(proj, "X.TXT"), 20, 2) // case-insensitive conflict
        val (_, res) = copy(OpKind.COPY, listOf("a" to src), "d", proj, ConflictPolicy.SKIP)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(listOf("X.TXT"), names(proj))
        assertEquals(20L, existing.length())
        assertEquals(ItemState.SKIPPED.name, dao.itemsMap.values.single().state)
    }

    @Test fun folderIntoItselfIsBlockedBeforeAnyWrite_T04() {
        val folder = File(a, "Music").apply { mkdirs() }
        write(File(folder, "one.mp3"), 100)
        val child = File(folder, "Inner").apply { mkdirs() }
        val (report, res) = copy(OpKind.COPY, listOf("a" to folder), "a", child)
        assertEquals(ItemProblem.INSIDE_SELF, report.items.single().problem)
        assertTrue(Blocker.NOTHING_TO_DO in report.blockers)
        assertEquals(BatchOutcome.FAILED, res.outcome)
        assertTrue(child.list()!!.isEmpty())
    }

    @Test fun folderCopyKeepsStructure() {
        val folder = File(a, "Album").apply { mkdirs() }
        write(File(folder, "1.jpg"), 1000, 1)
        write(File(folder, "sub/2.jpg"), 2000, 2)
        File(folder, "empty").mkdirs()
        val (_, res) = copy(OpKind.COPY, listOf("a" to folder), "d", d)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(sha(File(folder, "sub/2.jpg")), sha(File(d, "Album/sub/2.jpg")))
        assertTrue(File(d, "Album/empty").isDirectory)
        // Copy again: folders are never merged, a numbered folder is created.
        val (_, res2) = copy(OpKind.COPY, listOf("a" to folder), "d", d)
        assertEquals(BatchOutcome.DONE, res2.outcome)
        assertTrue(File(d, "Album (1)/1.jpg").exists())
    }

    @Test fun crossSourceMoveVerifiesThenDeletesSource() {
        val f = write(File(a, "clip.mp4"), 200_000, 5)
        val h = sha(f)
        val (_, res) = copy(OpKind.MOVE, listOf("a" to f), "d", d)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertFalse(f.exists())
        assertEquals(h, sha(File(d, "clip.mp4")))
        assertEquals(1, res.moved.size)
        assertTrue(res.moved.single().newKey.endsWith("/D/clip.mp4"))
    }

    @Test fun sameSourceMoveIsAtomic() {
        val f = write(File(a, "doc.pdf"), 1000)
        val target = File(a, "Docs").apply { mkdirs() }
        val (report, res) = copy(OpKind.MOVE, listOf("a" to f), "a", target)
        assertFalse(report.needsSpace)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertTrue(File(target, "doc.pdf").exists())
        assertFalse(f.exists())
        assertEquals(OperationEngine.MODE_ATOMIC, dao.itemsMap.values.single().mode)
    }

    @Test fun sourceChangingDuringReadIsNeverDeleted_T07() {
        val f = write(File(a, "live.log"), 50_000)
        srcs.backend("a").mutateSourceOnRead = f
        val (_, res) = copy(OpKind.MOVE, listOf("a" to f), "d", d)
        assertEquals(BatchOutcome.FAILED, res.outcome)
        assertTrue(f.exists())
        assertEquals("SOURCE_CHANGED", dao.itemsMap.values.single().errorCode)
        assertTrue(d.list()!!.isEmpty())
    }

    @Test fun destinationFailureKeepsSourceAndRetriesOnlyFailed_T06() {
        val ok1 = write(File(a, "1.bin"), 10_000, 1)
        val big = write(File(a, "2.bin"), 100_000, 2)
        val ok3 = write(File(a, "3.bin"), 10_000, 3)
        val bigHash = sha(big)
        srcs.backend("d").failWriteAfter = 60_000 // "card removed" at 60% of the big file
        val (_, res) = copy(OpKind.MOVE, listOf("a" to ok1, "a" to big, "a" to ok3), "d", d)
        // The small files fit under the limit only if the limit applies per stream: it does.
        assertEquals(BatchOutcome.PARTIAL, res.outcome)
        assertTrue(big.exists())
        assertEquals(bigHash, sha(big))
        assertTrue(noTemps(d))
        assertFalse(File(d, "2.bin").exists())
        srcs.backend("d").failWriteAfter = -1
        val requeued = runBlocking { engine.prepareRetry(res.opId) }
        assertEquals(1, requeued)
        val res2 = runBlocking { engine.run(res.opId) }
        assertEquals(BatchOutcome.DONE, res2.outcome)
        assertEquals(listOf("1.bin", "2.bin", "3.bin"), names(d))
        assertEquals(bigHash, sha(File(d, "2.bin")))
        assertFalse(big.exists())
    }

    @Test fun noSpaceIsReportedBeforeWriting() {
        val f = write(File(a, "huge.bin"), 10_000)
        srcs.backend("d").freeOverride = true
        srcs.backend("d").free = 5_000
        val report = runBlocking { engine.preflight(OpKind.COPY, listOf(srcs.ref("a", f)), srcs.ref("d", d)) }
        assertTrue(Blocker.NO_SPACE in report.blockers)
        srcs.backend("d").free = null // unknown capacity is not treated as zero
        val report2 = runBlocking { engine.preflight(OpKind.COPY, listOf(srcs.ref("a", f)), srcs.ref("d", d)) }
        assertFalse(Blocker.NO_SPACE in report2.blockers)
        assertEquals(null, report2.freeBytes)
    }

    @Test fun cancelAfter37ThenRetryFinishesRestWithoutDuplicates_T09() {
        val files = (1..100).map { write(File(a, "f%03d.dat".format(it)), 500, it) }
        val report = runBlocking { engine.preflight(OpKind.COPY, files.map { srcs.ref("a", it) }, srcs.ref("d", d)) }
        val id = runBlocking { engine.enqueue(report, ConflictPolicy.KEEP_BOTH) }
        var commits = 0
        engine.crashPoint = { step, _ ->
            if (step == "after-commit" && ++commits == 37) engine.cancel(id)
            false
        }
        val res = runBlocking { engine.run(id) }
        engine.crashPoint = null
        assertEquals(BatchOutcome.PARTIAL, res.outcome)
        val states = dao.itemsMap.values.groupingBy { it.state }.eachCount()
        assertEquals(37, states["DONE"])
        assertEquals(63, states["CANCELLED"])
        assertEquals(37, d.list()!!.size)
        assertEquals(63, runBlocking { engine.prepareRetry(id) })
        val res2 = runBlocking { engine.run(id) }
        assertEquals(BatchOutcome.DONE, res2.outcome)
        assertEquals(100, d.list()!!.size)
        assertTrue(d.list()!!.none { it.contains("(1)") })
        assertEquals(100, dao.opsMap[id]!!.doneItems)
    }

    private fun crashRun(step: String, kind: OpKind): Pair<String, File> {
        val f = write(File(a, "v.mp4"), 80_000, 11)
        val report = runBlocking { engine.preflight(kind, listOf(srcs.ref("a", f)), srcs.ref("d", d)) }
        val id = runBlocking { engine.enqueue(report, ConflictPolicy.KEEP_BOTH) }
        engine.crashPoint = { s, _ -> s == step }
        try { runBlocking { engine.run(id) } } catch (e: OperationEngine.SimulatedCrash) { }
        engine.crashPoint = null
        // "Process restart": a fresh engine on the same database.
        engine = OperationEngine(srcs, dao, FakeDest())
        runBlocking { engine.recover() }
        return id to f
    }

    @Test fun explicitRetryResumesRecoveredQueueOnlyOnce() = runBlocking {
        val (id, _) = crashRun("before-commit", OpKind.COPY)
        assertEquals(1, engine.prepareRetry(id))
        assertEquals(0, engine.prepareRetry(id))
        assertEquals(BatchOutcome.DONE, engine.run(id).outcome)
        assertEquals(listOf("v.mp4"), names(d))
    }

    @Test fun crashBeforeCommitRestartsCleanly_T08() {
        val (id, f) = crashRun("before-commit", OpKind.MOVE)
        assertEquals(BatchOutcome.INTERRUPTED.name, dao.opsMap[id]!!.state)
        assertTrue(noTemps(d))
        assertTrue(f.exists())
        val res = runBlocking { engine.run(id) }
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(listOf("v.mp4"), names(d))
        assertFalse(f.exists())
    }

    @Test fun crashAfterCommitNeverDeletesSourceBlindly_T08() {
        val (id, f) = crashRun("after-commit", OpKind.MOVE)
        val item = dao.itemsMap.values.single()
        assertEquals(ItemState.COPIED_SOURCE_REMAINS.name, item.state)
        assertTrue(f.exists())
        assertEquals(listOf("v.mp4"), names(d))
        val res = runBlocking { engine.run(id) }
        assertEquals(listOf("v.mp4"), names(d)) // no duplicate
        assertNotNull(res)
    }

    @Test fun crashBeforeSourceDeleteKeepsBoth_T08() {
        val (_, f) = crashRun("before-source-delete", OpKind.MOVE)
        assertEquals(ItemState.COPIED_SOURCE_REMAINS.name, dao.itemsMap.values.single().state)
        assertTrue(f.exists())
        assertEquals(sha(f), sha(File(d, "v.mp4")))
    }

    @Test fun crashAfterWriteOfCopyRequeuesWithoutDuplicate_T08() {
        val (id, _) = crashRun("after-write", OpKind.COPY)
        assertTrue(noTemps(d))
        val res = runBlocking { engine.run(id) }
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(listOf("v.mp4"), names(d))
    }

    @Test fun providerWithoutRenameWritesExclusiveFinalDocument() {
        val f = write(File(a, "n.txt"), 3000)
        srcs.backend("d").renameUnsupported = true
        val (_, res) = copy(OpKind.COPY, listOf("a" to f), "d", d)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(listOf("n.txt"), names(d))
        assertEquals(sha(f), sha(File(d, "n.txt")))
    }

    @Test fun revokedSourceFailsWithoutWriting_T02() {
        val f = write(File(a, "r.txt"), 10)
        srcs.denied += "a"
        val (report, res) = copy(OpKind.COPY, listOf("a" to f), "d", d)
        assertEquals(ItemProblem.ACCESS_DENIED, report.items.single().problem)
        assertEquals(BatchOutcome.FAILED, res.outcome)
        assertTrue(d.list()!!.isEmpty())
    }

    // ---- build 4

    private val old = 1_600_000_000_000L

    @Test fun copyAndMoveKeepTheModifiedDate() {
        val f = write(File(a, "photo.jpg"), 5000); f.setLastModified(old)
        val g = write(File(a, "trip/video.mp4"), 5000); g.setLastModified(old + 60_000)
        g.parentFile.setLastModified(old + 120_000)
        copy(OpKind.COPY, listOf("a" to f, "a" to g.parentFile), "b", b)
        assertEquals(old, File(b, "photo.jpg").lastModified())
        assertEquals(old + 60_000, File(b, "trip/video.mp4").lastModified())
        assertEquals(old + 120_000, File(b, "trip").lastModified())
        copy(OpKind.MOVE, listOf("a" to f), "c", c)
        assertEquals(old, File(c, "photo.jpg").lastModified())
        assertFalse(f.exists())
    }

    @Test fun moveFlushesTheCopyBeforeDeletingTheOriginal() {
        val f = write(File(a, "x.bin"), 9000)
        copy(OpKind.MOVE, listOf("a" to f), "b", b)
        assertTrue("sync" in srcs.backend("b").calls)
        assertFalse(f.exists())
    }

    @Test fun moveKeepsTheOriginalWhenTheCopyCannotBeFlushed() {
        val f = write(File(a, "x.bin"), 9000)
        srcs.backend("b").syncResult = net.iegy.mofile.core.backend.StorageResult.Failure(net.iegy.mofile.core.backend.ErrorCode.IO)
        copy(OpKind.MOVE, listOf("a" to f), "b", b)
        assertTrue(f.exists())
        assertEquals(ItemState.COPIED_SOURCE_REMAINS.name, dao.itemsMap.values.single().state)
        assertEquals(sha(f), sha(File(b, "x.bin")))
    }

    @Test fun copyingManyFilesDoesNotListTheDestinationForEachOne() {
        val files = (1..300).map { "a" to write(File(a, "IMG_$it.jpg"), 20, it) }
        val (_, res) = copy(OpKind.COPY, files, "b", b)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals(300, b.list()!!.size)
        assertTrue("listed ${srcs.backend("b").lists} times", srcs.backend("b").lists <= 3)
        assertTrue("${dao.itemWrites} database writes", dao.itemWrites <= 4 * 300)
    }

    @Test fun fileAppearingAtTheLastMomentIsNeverReplaced() {
        val f = write(File(a, "x.txt"), 100, 1)
        srcs.backend("b").beforeRename = { n -> File(b, n).writeText("someone else") }
        val (_, res) = copy(OpKind.COPY, listOf("a" to f), "b", b)
        assertEquals(BatchOutcome.DONE, res.outcome)
        assertEquals("someone else", File(b, "x.txt").readText())
        assertEquals(sha(f), sha(File(b, "x (1).txt")))
        assertTrue(noTemps(b))
    }

    @Test fun smallActionsDoNotWaitForALongCopy() = runBlocking {
        val f = write(File(a, "big.bin"), 9000)
        val hold = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        srcs.backend("a").onRead = { started.countDown(); hold.await() }
        val report = engine.preflight(OpKind.COPY, listOf(srcs.ref("a", f)), srcs.ref("b", b))
        val id = engine.enqueue(report, ConflictPolicy.KEEP_BOTH)
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) { engine.run(id) }
        started.await()
        try {
            assertEquals("done", kotlinx.coroutines.withTimeoutOrNull(3000) { engine.exclusive { "done" } })
        } finally { hold.countDown() }
        job.join()
        assertTrue(File(b, "big.bin").exists())
    }

    @Test fun crashRightAfterACopyIsCommittedDoesNotCopyItTwice() = runBlocking {
        val (id, _) = crashRun("after-commit", OpKind.COPY)
        engine.recover()
        assertEquals(ItemState.DONE.name, dao.itemsMap.values.single().state)
        engine.crashPoint = null
        engine.prepareRetry(id)
        engine.run(id)
        assertEquals(listOf("v.mp4"), names(d))
    }
}
