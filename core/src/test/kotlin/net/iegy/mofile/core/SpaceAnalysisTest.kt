package net.iegy.mofile.core

import net.iegy.mofile.core.analysis.ScanFile
import net.iegy.mofile.core.analysis.SpaceAnalysis
import org.junit.Assert.assertEquals
import org.junit.Test

class SpaceAnalysisTest {
    @Test fun totalsAreIndependentOfDisplayLimitAndAncestorDepth() {
        val files = sequence {
            for (i in 1..10000) yield(ScanFile("$i", "/primary/Download/one", "f$i", i.toLong(), i.toLong()))
            yield(ScanFile("unknown", "/primary/Download", "file", null, null))
        }.constrainOnce()
        val report = SpaceAnalysis.report(files.asIterable(), Long.MAX_VALUE, largeBytes = 9999, top = 3)
        assertEquals(10001, report.scannedFiles)
        assertEquals(50005000L, report.knownBytes)
        assertEquals(1, report.unknownSizeFiles)
        assertEquals(listOf("10000", "9999"), report.largeFiles.map { it.key })
        assertEquals(listOf("1", "2", "3"), report.oldDownloads.map { it.key })
        assertEquals(report.knownBytes, report.largestFolders.first().bytes)
    }
}
