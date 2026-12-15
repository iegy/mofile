package net.iegy.mofile.core

import net.iegy.mofile.core.basket.BasketLogic
import net.iegy.mofile.core.dup.DupCandidate
import net.iegy.mofile.core.dup.DuplicateFinder
import net.iegy.mofile.core.naming.FileNames
import net.iegy.mofile.core.naming.NaturalOrder
import net.iegy.mofile.core.ops.BatchOutcome
import net.iegy.mofile.core.ops.ItemState
import net.iegy.mofile.core.ops.Preflight
import net.iegy.mofile.core.ops.StateMachine
import net.iegy.mofile.core.rename.BatchRenamePlanner
import net.iegy.mofile.core.rename.RenameInput
import net.iegy.mofile.core.rename.RenamePattern
import net.iegy.mofile.core.rename.RenameStatus
import net.iegy.mofile.core.suggest.DestinationRanker
import net.iegy.mofile.core.suggest.DestinationUse
import net.iegy.mofile.core.suggest.SuggestionReason
import net.iegy.mofile.core.naming.Category
import net.iegy.mofile.core.util.safeAdd
import net.iegy.mofile.core.util.sumKnown
import net.iegy.mofile.core.zip.ZipBudget
import net.iegy.mofile.core.zip.ZipGuard
import net.iegy.mofile.core.zip.ZipLimits
import net.iegy.mofile.core.zip.ZipPathCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun arabicNumbersAndLatinLettersHaveATransitiveOrder() {
        val order = NaturalOrder
        val names = listOf("2", "١", "a", "10", "۹", "عربي", "١٠", "a٠", "a1")
        for (a in names) for (b in names) for (c in names) {
            if (order.compare(a, b) < 0 && order.compare(b, c) < 0) {
                assertTrue(order.compare(a, c) < 0)
            }
        }
    }

    @Test fun t05_keepBothNumbersBeforeExtension() {
        val existing = mutableSetOf("song.mp3", "song (1).mp3")
        assertEquals("song (2).mp3", FileNames.keepBothName("song.mp3") { it in existing })
        assertEquals("archive (1).tar.gz", FileNames.keepBothName("archive.tar.gz") { it == "archive.tar.gz" })
        assertEquals(".nomedia (1)", FileNames.keepBothName(".nomedia") { it == ".nomedia" })
        assertEquals("free.txt", FileNames.keepBothName("free.txt") { false })
    }

    @Test fun t16_misleadingExtension() {
        assertTrue(FileNames.misleadingExtension("invoice.pdf", "image/png"))
        assertFalse(FileNames.misleadingExtension("photo.jpg", "image/jpeg"))
        assertEquals("apk", FileNames.extension("photo.jpg.apk"))
    }

    @Test fun naturalOrder() {
        val l = listOf("file10.txt", "file2.txt", "File1.txt", "ملف ١٠", "ملف ٢").sortedWith(NaturalOrder)
        assertEquals(listOf("File1.txt", "file2.txt", "file10.txt", "ملف ٢", "ملف ١٠"), l)
    }

    @Test fun naturalOrderIgnoresLeadingZerosAndOrdersBigFolders() {
        assertEquals(0, Integer.signum(NaturalOrder.compare("a007b", "a007b")))
        assertTrue(NaturalOrder.compare("file_0002.txt", "file_0010.txt") < 0)
        assertTrue(NaturalOrder.compare("file_10.txt", "file_009.txt") > 0)
        assertTrue(NaturalOrder.compare("x01", "x1") != 0) // equal numbers, then the longer name comes later
        val names = (0 until 3000).map { "file_%04d.txt".format(it) }.shuffled(java.util.Random(7))
        assertEquals((0 until 3000).map { "file_%04d.txt".format(it) }, names.sortedWith(NaturalOrder))
    }

    @Test fun t04_copyIntoSelfOrDescendantBlocked() {
        val src = "s|/a"
        assertEquals(true, Preflight.isInsideSelf(src, listOf("s|/a/b/c", "s|/a/b", "s|/a", "s|/")))
        assertEquals(true, Preflight.isInsideSelf(src, listOf("s|/a")))
        assertEquals(false, Preflight.isInsideSelf(src, listOf("s|/ab", "s|/")))
        assertNull(Preflight.isInsideSelf(src, null))
    }

    @Test fun t03_basketDedupAndNesting() {
        val r1 = BasketLogic.add(emptyList(), listOf("a", "b", "c", "d"))
        val r2 = BasketLogic.add(r1.added, listOf("b"))
        assertEquals(4, r1.added.size)
        assertEquals(listOf("b"), r2.duplicates)
        val anc = mapOf("child" to listOf("folder", "root"), "folder" to listOf("root"), "x" to listOf("root"))
        assertEquals(listOf("folder", "x"), BasketLogic.forExecution(listOf("folder", "child", "x")) { anc[it] })
    }

    @Test fun t15_duplicatesConfirmedAndSavings() {
        val mb40 = 40_000_000L
        val files = listOf(
            DupCandidate("a", "ia", mb40), DupCandidate("b", "ib", mb40), DupCandidate("c", "ic", mb40),
            DupCandidate("x", "ix", 100), DupCandidate("y", "iy", 100), // same size+sample, middle differs
            DupCandidate("z1", "iz", 0), DupCandidate("z2", "iz2", 0), // zero-byte ignored
            DupCandidate("a2", "ia", mb40), // same identity as "a": not a copy
        )
        val content = mapOf("a" to "AAA", "a2" to "AAA", "b" to "AAA", "c" to "AAA", "x" to "X1", "y" to "X2")
        val finder = DuplicateFinder(
            sampleHash = { if (it.key in setOf("x", "y")) "same-sample" else content[it.key] },
            fullHash = { content[it.key] },
            bytesEqual = { p, q -> content[p.key] == content[q.key] },
        )
        val groups = finder.find(files)
        assertEquals(1, groups.size)
        assertEquals(3, groups[0].members.size)
        assertEquals(80_000_000L, DuplicateFinder.totalSavings(groups))
    }

    @Test fun t18_zipGuard() {
        assertTrue(ZipGuard.check("docs/a.txt") is ZipPathCheck.Ok)
        assertTrue(ZipGuard.check("../evil.sh") is ZipPathCheck.Rejected)
        assertTrue(ZipGuard.check("a/../../evil") is ZipPathCheck.Rejected)
        assertTrue(ZipGuard.check("/etc/passwd") is ZipPathCheck.Rejected)
        assertTrue(ZipGuard.check("C:/x") is ZipPathCheck.Rejected)
        assertTrue(ZipGuard.check("a\\..\\b") is ZipPathCheck.Rejected)
        assertTrue(ZipGuard.check((1..40).joinToString("/") { "d" }) is ZipPathCheck.Rejected)
        assertFalse(ZipGuard.isInside("/out/dest", "/out/dest2/x"))
        assertTrue(ZipGuard.isInside("/out/dest", "/out/dest/x"))
        val b = ZipBudget(ZipLimits(maxEntries = 2, maxTotalBytes = 10))
        assertTrue(b.onEntry()); assertTrue(b.onEntry()); assertFalse(b.onEntry())
        assertTrue(b.onBytes(10)); assertFalse(b.onBytes(1))
    }

    @Test fun t19_renameCyclesCaseAndDuplicates() {
        val swap = listOf(RenameInput("1", "a.txt", null, false), RenameInput("2", "b.txt", null, false))
        val plan = BatchRenamePlanner.plan(swap, RenamePattern.FindReplace("a", "b"), siblings = emptySet())
        // a.txt -> b.txt collides with b.txt -> b.txt (unchanged) => duplicate target, not executable
        assertFalse(plan.executable)
        assertEquals(RenameStatus.DUPLICATE_TARGET, plan.items[0].status)

        val seq = listOf(RenameInput("1", "IMG_2.jpg", null, false), RenameInput("2", "IMG_1.jpg", null, false))
        val p2 = BatchRenamePlanner.plan(seq, RenamePattern.Sequence("IMG_", start = 1, digits = 1), siblings = emptySet())
        // IMG_2 -> IMG_1 and IMG_1 -> IMG_2: a swap, needs staging through temp names
        assertTrue(p2.executable)
        assertTrue(p2.needsStaging)
        assertEquals(4, p2.steps.size)

        val case = listOf(RenameInput("1", "photo.JPG", null, false))
        val p3 = BatchRenamePlanner.plan(case, RenamePattern.FindReplace("photo", "Photo"), siblings = emptySet())
        assertTrue(p3.needsStaging)

        val outside = BatchRenamePlanner.plan(listOf(RenameInput("1", "x.txt", null, false)), RenamePattern.Sequence("Project_"), siblings = setOf("project_001.txt"))
        assertEquals(RenameStatus.EXISTS_OUTSIDE_BATCH, outside.items[0].status)

        val ok = BatchRenamePlanner.plan(listOf(RenameInput("1", "clip.mp4", null, false)), RenamePattern.Sequence("Project_"), siblings = emptySet())
        assertEquals("Project_001.mp4", ok.items[0].newName)
    }

    @Test fun stateMachineAndOutcome() {
        assertTrue(StateMachine.canMove(ItemState.QUEUED, ItemState.PREFLIGHT))
        assertFalse(StateMachine.canMove(ItemState.DONE, ItemState.QUEUED))
        assertEquals(BatchOutcome.DONE, StateMachine.outcome(listOf(ItemState.DONE, ItemState.SKIPPED)))
        assertEquals(BatchOutcome.PARTIAL, StateMachine.outcome(listOf(ItemState.DONE, ItemState.FAILED)))
        assertEquals(BatchOutcome.PARTIAL, StateMachine.outcome(listOf(ItemState.DONE, ItemState.COPIED_SOURCE_REMAINS)))
        assertEquals(BatchOutcome.RUNNING, StateMachine.outcome(listOf(ItemState.DONE, ItemState.RUNNING)))
        // T08: never repeat a pending delete blindly
        assertEquals(ItemState.COPIED_SOURCE_REMAINS, StateMachine.reconcile(ItemState.SOURCE_DELETE_PENDING, true, destinationVerified = true, sourceStillPresent = true))
        assertEquals(ItemState.DONE, StateMachine.reconcile(ItemState.SOURCE_DELETE_PENDING, true, destinationVerified = true, sourceStillPresent = false))
        assertEquals(ItemState.QUEUED, StateMachine.reconcile(ItemState.RUNNING, true, destinationVerified = false, sourceStillPresent = true))
        assertEquals(ItemState.DONE, StateMachine.reconcile(ItemState.COMMITTING, false, destinationVerified = true, sourceStillPresent = true))
    }

    @Test fun t17_overflowSafeSums() {
        assertEquals(Long.MAX_VALUE, safeAdd(Long.MAX_VALUE - 1, 10))
        assertEquals(5L * 1024 * 1024 * 1024, sumKnown(listOf(4L * 1024 * 1024 * 1024, 1024L * 1024 * 1024)))
        assertNull(sumKnown(listOf(1L, null)))
    }

    @Test fun destinationSuggestions() {
        val h = listOf(
            DestinationUse("p", null, 1, 10, pinned = true, valid = true),
            DestinationUse("aud", Category.AUDIO, 5, 20, pinned = false, valid = true),
            DestinationUse("aud2", Category.AUDIO, 1, 50, pinned = false, valid = true),
            DestinationUse("gone", Category.AUDIO, 50, 60, pinned = false, valid = false),
            DestinationUse("img", Category.IMAGE, 1, 70, pinned = false, valid = true),
        )
        val s = DestinationRanker.suggest(h, Category.AUDIO)
        assertEquals(listOf("p", "aud", "aud2"), s.map { it.destKey })
        assertEquals(SuggestionReason.LAST_USED_FOR_TYPE, s[2].reason)
    }
}
