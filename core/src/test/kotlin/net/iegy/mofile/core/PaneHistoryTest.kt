package net.iegy.mofile.core

import net.iegy.mofile.core.nav.PaneHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaneHistoryTest {
    /** Follows how the browser pane uses the history: open pushes, Back pops without pushing. */
    private class Pane(start: String) {
        val h = PaneHistory<String>(max = 5)
        var at = start
        fun open(p: String) { h.moved(at, p, push = true); at = p }
        fun back(): Boolean { val p = h.popBack(at) ?: return false; h.moved(at, p, push = false); at = p; return true }
        fun switch() { h.previous?.let { open(it) } }
    }

    @Test fun backWalksOpenedFoldersInReverse() {
        val p = Pane("places")
        p.open("/a"); p.open("/a/b"); p.open("/a/b/c")
        assertEquals(true, p.back()); assertEquals("/a/b", p.at)
        assertEquals(true, p.back()); assertEquals("/a", p.at)
        assertEquals(true, p.back()); assertEquals("places", p.at)
        assertEquals(false, p.back())
    }

    @Test fun quickSwitchTogglesBetweenLastTwoFolders() {
        val p = Pane("places")
        p.open("/Documents"); p.open("/Pictures/Trip")
        p.switch(); assertEquals("/Documents", p.at)
        p.switch(); assertEquals("/Pictures/Trip", p.at)
        p.switch(); assertEquals("/Documents", p.at)
    }

    @Test fun quickSwitchAfterBackReturnsToTheFolderJustLeft() {
        val p = Pane("places")
        p.open("/a"); p.open("/a/b")
        p.back()
        assertEquals("/a", p.at)
        p.switch()
        assertEquals("/a/b", p.at)
    }

    @Test fun twoPanesKeepIndependentHistories() {
        val left = Pane("places"); val right = Pane("places")
        left.open("/Documents"); right.open("/Pictures"); right.open("/Pictures/Trip")
        left.back()
        assertEquals("places", left.at)
        assertEquals("/Pictures/Trip", right.at)
        right.back()
        assertEquals("/Pictures", right.at)
        assertEquals(false, left.back())
    }

    @Test fun historyIsCappedAndBackStillEnds() {
        val p = Pane("0")
        for (i in 1..20) p.open("$i")
        assertEquals(5, p.h.size)
        var steps = 0
        while (p.back()) steps++
        assertEquals(5, steps)
        assertEquals("15", p.at)
    }

    @Test fun openingTheSameFolderAddsNothing() {
        val p = Pane("places")
        p.open("/a"); p.open("/a")
        assertEquals(1, p.h.size)
        assertEquals("places", p.h.previous)
    }

    @Test fun forgetRemovesAPlaceEverywhere() {
        val p = Pane("places")
        p.open("/sd/x"); p.open("/a"); p.open("/sd/x"); p.open("/b")
        p.h.forget("/sd/x")
        assertEquals(true, p.back()); assertEquals("/a", p.at)
        assertEquals(true, p.back()); assertEquals("places", p.at)
        val q = Pane("places"); q.open("/gone"); q.open("/x")
        assertEquals("/gone", q.h.previous)
        q.h.forget("/gone")
        assertNull(q.h.previous)
    }
}
