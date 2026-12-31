package net.iegy.mofile.storage.engine

import net.iegy.mofile.core.backend.StorageResult
import net.iegy.mofile.core.model.AccessState
import net.iegy.mofile.core.model.NodeRef
import net.iegy.mofile.core.model.Source
import net.iegy.mofile.core.model.SourceKind
import net.iegy.mofile.storage.backend.LocalBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StorageIdentityTest {
    private fun local(id: String, path: String) =
        Source(id, SourceKind.LOCAL_FS, "Storage", path, path, AccessState.GRANTED, 0)

    private fun tree(id: String, root: String, authority: String = "com.android.externalstorage.documents") =
        Source(id, SourceKind.SAF_TREE, "Storage", "content://$authority/tree/$root", root, AccessState.GRANTED, 0)

    @Test fun oneVolumeAndTwoOverlappingGrantsCountOnceButRemainSelectable() {
        val primary = local("p", "/storage/emulated/0")
        val docs = tree("docs", "primary:Documents")
        val nested = tree("child", "home:Work")
        val sd = local("card", "/storage/1234-ABCD")
        val sources = listOf(nested, docs, primary, local("legacy", "/sdcard"), sd, tree("music", "1234-ABCD:Music"))
        assertEquals(listOf(primary, sd), Identity.coverage(sources))
        assertEquals(listOf(nested), Identity.coverage(sources, nested.id))
        assertEquals(listOf(docs), Identity.coverage(listOf(nested, docs, primary.copy(accessState = AccessState.REVOKED))))
    }

    @Test fun siblingPrefixesAndOpaqueProvidersAreIndependent() {
        val roots = listOf(tree("a", "primary:DCIM"), tree("b", "primary:DCIM2"),
            tree("c", "123", "example.a"), tree("d", "123", "example.b"))
        assertEquals(roots, Identity.coverage(roots + tree("alias", "123", "example.a")))
        assertEquals("/sdcard2/x", Identity.normalize("/sdcard2/x"))
    }

    @Test fun localOperationsStayInRootAndNeverFollowLinks() {
        val base = Files.createTempDirectory("mofile-scope").toFile()
        try {
            val root = File(base, "root").apply { mkdir() }
            val outside = File(base, "outside").apply { mkdir() }
            val keep = File(outside, "keep").apply { writeText("original") }
            val b = LocalBackend("s", root.path)
            val link = Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
            val dir = NodeRef("s", root.path)
            for (path in listOf("$root/../outside/keep", "$link/keep", "$link")) {
                val ref = NodeRef("s", path)
                assertTrue(b.openRead(ref) is StorageResult.Failure)
                assertTrue(b.openWrite(ref) is StorageResult.Failure)
                assertTrue(b.delete(ref) is StorageResult.Failure)
            }
            assertTrue(b.findChild(dir, "../outside") is StorageResult.Failure)
            assertTrue(b.rename(dir, "oops") is StorageResult.Failure)
            assertEquals("original", keep.readText())
            Files.delete(link)
        } finally { base.deleteRecursively() }
    }

    @Test fun emptyFolderCleanupRefusesANewChild() {
        val root = Files.createTempDirectory("mofile-clean").toFile()
        try {
            val folder = File(root, "moving").apply { mkdir() }
            val keep = File(folder, "new").apply { writeText("new data") }
            val b = LocalBackend("s", root.path)
            assertTrue(b.deleteEmptyDirectory(NodeRef("s", folder.path)) is StorageResult.Failure)
            assertEquals("new data", keep.readText())
        } finally { root.deleteRecursively() }
    }
}
