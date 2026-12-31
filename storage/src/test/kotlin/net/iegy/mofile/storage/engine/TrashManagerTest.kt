package net.iegy.mofile.storage.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import net.iegy.mofile.storage.db.TrashDao
import net.iegy.mofile.storage.db.TrashRecordEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FakeTrash : TrashDao {
    val map = LinkedHashMap<String, TrashRecordEntity>()
    private val tick = MutableStateFlow(0)
    override fun observe(): Flow<List<TrashRecordEntity>> = tick.map { map.values.filter { it.state == "TRASHED" } }
    override suspend fun get(id: String) = map[id]
    override suspend fun all() = map.values.toList()
    override suspend fun forSource(sourceId: String) = map.values.filter { it.sourceId == sourceId && it.state == "TRASHED" }
    override suspend fun upsert(r: TrashRecordEntity) { map[r.id] = r; tick.value++ }
    override suspend fun setState(id: String, state: String) { map[id]?.let { map[id] = it.copy(state = state) }; tick.value++ }
}

class TrashManagerTest {
    private lateinit var base: File
    private lateinit var a: File
    private lateinit var b: File
    private lateinit var srcs: TestSources
    private lateinit var dao: FakeTrash
    private lateinit var ops: FakeOps
    private lateinit var tm: TrashManager

    @Before fun setUp() {
        base = Files.createTempDirectory("mofile-trash").toFile()
        a = File(base, "A").apply { mkdirs() }
        b = File(base, "B").apply { mkdirs() }
        srcs = TestSources(mapOf("a" to a, "b" to b))
        dao = FakeTrash()
        ops = FakeOps()
        tm = TrashManager(srcs, dao, ops, OperationEngine(srcs, ops, null))
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun file(f: File, text: String): File { f.parentFile.mkdirs(); f.writeText(text); return f }
    private val trashDir get() = File(a, TrashManager.TRASH_DIR)

    @Test fun secondRestoreAndPurgeCannotTouchAnAlreadyRestoredFile() = runBlocking {
        val f = file(File(a, "Docs/keep.txt"), "important")
        val id = tm.trash(listOf(srcs.ref("a", f))).single().recordId!!
        assertEquals(RestoreOutcome.RESTORED, tm.restore(id).outcome)
        assertEquals(RestoreOutcome.MISSING, tm.restore(id).outcome)
        val movedOut = File(a, TrashManager.trashedName(id, f.name))
        assertTrue(f.renameTo(movedOut))
        dao.upsert(dao.map.getValue(id).copy(trashedKey = srcs.ref("a", movedOut).key(), state = TrashManager.STATE_TRASHED))
        assertEquals(0, tm.deleteForever(listOf(id)))
        assertEquals("important", movedOut.readText())
    }

    @Test fun trashMovesIntoHiddenFolderWithSidecarAndNomedia() = runBlocking {
        val f = file(File(a, "Docs/report.pdf"), "v1")
        val r = tm.trash(listOf(srcs.ref("a", f))).single()
        assertEquals(TrashOutcome.TRASHED, r.outcome)
        assertFalse(f.exists())
        val id = r.recordId!!
        assertTrue(File(trashDir, ".nomedia").exists())
        assertTrue(File(trashDir, TrashManager.trashedName(id, "report.pdf")).exists())
        assertTrue(File(trashDir, id + TrashManager.SIDECAR_SUFFIX).exists())
        assertEquals("TRASHED", dao.map[id]!!.state)
        assertEquals("a/Docs", dao.map[id]!!.originalParentLabel)
    }

    // T10: restore when a file with the same name now exists -> keep both, nothing replaced.
    @Test fun restoreKeepsBothWhenNameIsTaken() = runBlocking {
        val f = file(File(a, "Docs/report.pdf"), "old")
        val id = tm.trash(listOf(srcs.ref("a", f))).single().recordId!!
        file(File(a, "Docs/report.pdf"), "new")
        val res = tm.restore(id)
        assertEquals(RestoreOutcome.RESTORED, res.outcome)
        assertEquals("report (1).pdf", res.finalName)
        assertEquals("new", File(a, "Docs/report.pdf").readText())
        assertEquals("old", File(a, "Docs/report (1).pdf").readText())
        assertFalse(File(trashDir, id + TrashManager.SIDECAR_SUFFIX).exists())
        assertEquals("RESTORED", dao.map[id]!!.state)
    }

    @Test fun restoreAsksForDestinationWhenParentIsGoneAndRefusesOtherSource() = runBlocking {
        val f = file(File(a, "Gone/x.txt"), "x")
        val id = tm.trash(listOf(srcs.ref("a", f))).single().recordId!!
        File(a, "Gone").deleteRecursively()
        assertEquals(RestoreOutcome.NEEDS_DESTINATION, tm.restore(id).outcome)
        assertEquals(RestoreOutcome.DESTINATION_OTHER_SOURCE, tm.restore(id, srcs.ref("b", b)).outcome)
        val alt = File(a, "Elsewhere").apply { mkdirs() }
        val res = tm.restore(id, srcs.ref("a", alt))
        assertEquals(RestoreOutcome.RESTORED, res.outcome)
        assertEquals("x", File(alt, "x.txt").readText())
    }

    // T12: items that cannot go to the recoverable trash are classified, never silently deleted.
    @Test fun classifySeparatesUnrecoverableItems() = runBlocking {
        val f = file(File(a, "keep.txt"), "k")
        val id = tm.trash(listOf(srcs.ref("a", file(File(a, "t.txt"), "t")))).single().recordId!!
        val inTrash = File(trashDir, TrashManager.trashedName(id, "t.txt"))
        val (ok, no) = tm.classify(listOf(srcs.ref("a", f), srcs.ref("a", a), srcs.ref("a", inTrash)))
        assertEquals(listOf(srcs.ref("a", f)), ok)
        assertEquals(2, no.size)
        val r = tm.trash(listOf(srcs.ref("a", a))).single()
        assertEquals(TrashOutcome.NOT_RECOVERABLE, r.outcome)
        assertTrue(a.exists() && f.exists())
    }

    // T11: permanent delete only affects trashed items; deleteForever ignores restored records.
    @Test fun deleteForeverRemovesOnlyTrashedItems() = runBlocking {
        val f1 = file(File(a, "one.txt"), "1")
        val f2 = file(File(a, "two.txt"), "2")
        val ids = tm.trash(listOf(srcs.ref("a", f1), srcs.ref("a", f2))).map { it.recordId!! }
        tm.restore(ids[1])
        assertEquals(1, tm.deleteForever(ids))
        assertFalse(File(trashDir, TrashManager.trashedName(ids[0], "one.txt")).exists())
        assertEquals("DELETED", dao.map[ids[0]]!!.state)
        assertEquals("2", File(a, "two.txt").readText())
    }

    @Test fun sidecarsReimportAfterDatabaseLossAndReconcileMarksMissing() = runBlocking {
        val f = file(File(a, "Pics/p.jpg"), "p")
        val g = file(File(a, "q.txt"), "q")
        val ids = tm.trash(listOf(srcs.ref("a", f), srcs.ref("a", g))).map { it.recordId!! }
        dao.map.clear()
        assertEquals(2, tm.importSidecars("a"))
        val rec = dao.map[ids[0]]
        assertNotNull(rec)
        assertEquals("p.jpg", rec!!.originalName)
        assertEquals(RestoreOutcome.RESTORED, tm.restore(ids[0]).outcome)
        assertEquals("p", File(a, "Pics/p.jpg").readText())
        File(trashDir, TrashManager.trashedName(ids[1], "q.txt")).delete()
        tm.reconcile()
        assertEquals("MISSING", dao.map[ids[1]]!!.state)
    }

    @Test fun malformedSidecarIsIgnored() = runBlocking {
        val id = tm.trash(listOf(srcs.ref("a", file(File(a, "z.txt"), "z")))).single().recordId!!
        File(trashDir, id + TrashManager.SIDECAR_SUFFIX).writeText("{not json")
        dao.map.clear()
        assertEquals(0, tm.importSidecars("a"))
    }

    @Test fun revokedSourceCannotBeTrashed() = runBlocking {
        val f = file(File(a, "s.txt"), "s")
        srcs.denied += "a"
        assertEquals(TrashOutcome.FAILED, tm.trash(listOf(srcs.ref("a", f))).single().outcome)
        assertTrue(f.exists())
    }

    /** The app died after the file reached the trash folder and before that was written down. */
    private suspend fun dieAfterMove(f: File, renamed: Boolean): String {
        val id = tm.trash(listOf(srcs.ref("a", f))).single().recordId!!
        val stored = File(trashDir, TrashManager.trashedName(id, f.name))
        if (!renamed) assertTrue(stored.renameTo(File(trashDir, f.name)))
        File(trashDir, id + TrashManager.SIDECAR_SUFFIX).delete()
        dao.map[id] = dao.map[id]!!.copy(trashedKey = "", state = "MOVING")
        return id
    }

    @Test fun fileCaughtMidMoveByACrashShowsUpInTheTrashAndRestores() = runBlocking {
        for (renamed in listOf(true, false)) {
            val f = file(File(a, "Docs/letter$renamed.txt"), "dear")
            val id = dieAfterMove(f, renamed)
            tm.reconcile()
            assertEquals("TRASHED", dao.map[id]!!.state)
            assertTrue(File(trashDir, id + TrashManager.SIDECAR_SUFFIX).exists())
            assertEquals(RestoreOutcome.RESTORED, tm.restore(id).outcome)
            assertEquals("dear", f.readText())
        }
    }

    @Test fun filesLostByOlderBuildsAreFoundAgain() = runBlocking {
        val f = file(File(a, "old.txt"), "o")
        val id = dieAfterMove(f, renamed = true)
        dao.map[id] = dao.map[id]!!.copy(state = "MISSING")
        tm.reconcile()
        assertEquals("TRASHED", dao.map[id]!!.state)
    }

    @Test fun crashBeforeTheMoveLeavesTheFileWhereItWas() = runBlocking {
        val f = file(File(a, "stay.txt"), "s")
        val other = tm.trash(listOf(srcs.ref("a", file(File(a, "sub/stay.txt"), "another")))).single().recordId!!
        dao.map["deadbeef-1"] = dao.map[other]!!.copy(id = "deadbeef-1", trashedKey = "", state = "MOVING", originalName = "stay.txt")
        tm.reconcile()
        assertEquals("ABANDONED", dao.map["deadbeef-1"]!!.state)
        assertEquals("TRASHED", dao.map[other]!!.state)
        assertEquals("s", f.readText())
    }

    @Test fun deleteForeverWorksWhenTheTrashNameWasNeverChanged() = runBlocking {
        val id = dieAfterMove(file(File(a, "n.txt"), "n"), renamed = false)
        dao.map[id] = dao.map[id]!!.copy(trashedKey = srcs.ref("a", File(trashDir, "n.txt")).key(), state = "TRASHED")
        assertEquals(1, tm.deleteForever(listOf(id)))
        assertFalse(File(trashDir, "n.txt").exists())
    }
}
