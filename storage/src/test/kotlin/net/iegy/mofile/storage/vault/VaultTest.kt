package net.iegy.mofile.storage.vault

import kotlinx.coroutines.runBlocking
import net.iegy.mofile.core.backend.ErrorCode
import net.iegy.mofile.core.vault.Kdf
import net.iegy.mofile.storage.engine.TestSources
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class VaultTest {
    private lateinit var base: File
    private lateinit var a: File
    private lateinit var srcs: TestSources
    private lateinit var dir: File
    private lateinit var keyCopy: File
    private lateinit var vault: Vault

    @Before fun setUp() {
        base = Files.createTempDirectory("mofile-vault").toFile()
        a = File(base, "phone").apply { mkdirs() }
        srcs = TestSources(mapOf("a" to a))
        dir = File(a, Vault.DIR); keyCopy = File(base, "private/keys.mfk")
        vault = fresh()
    }
    @After fun tearDown() { base.deleteRecursively() }

    private fun fresh() = Vault(dir, keyCopy, srcs, Kdf(64, 1))
    private fun put(path: String, text: String) = File(a, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(1_600_000_000_000) }
    private fun add(vararg f: File, cancelled: () -> Boolean = { false }) = runBlocking { vault.add(f.map { srcs.ref("a", it) }, { _, _ -> }, cancelled) }
    private fun restore(dest: File? = null, ids: List<String> = vault.items.value.map { it.id }) = runBlocking { vault.restore(ids, dest?.let { srcs.ref("a", it) }, { _, _ -> }, { false }) }
    private fun names() = vault.items.value.map { it.meta.folder + "/" + it.meta.name }.toSet()

    @Test fun filesAndFoldersGoInAndComeBackAsTheyWere() = runBlocking<Unit> {
        val f = put("Pics/me.jpg", "picture"); put("Trip/a.txt", "one"); put("Trip/day 2/b.txt", "two")
        val code = vault.create("long password")
        val r = add(f, File(a, "Trip"))
        assertEquals(VaultAdded(3, 0, 0, null), r)
        assertFalse(f.exists()); assertFalse("the emptied folder goes too", File(a, "Trip").exists())
        assertEquals(setOf("/me.jpg", "Trip/a.txt", "Trip/day 2/b.txt"), names())
        // A different run of the app, opened with the recovery key.
        vault.lock(); assertTrue(vault.items.value.isEmpty()); assertNull(vault.stream("x"))
        vault = fresh(); assertEquals(Vault.State.LOCKED, vault.state.value)
        assertFalse(vault.unlock("wrong password")); assertTrue(vault.unlockWithRecovery(code))
        assertEquals("picture", vault.stream(vault.items.value.first { it.meta.name == "me.jpg" }.id)!!.use { String(it.readBytes()) })
        val back = restore()
        assertEquals(3, back.restored); assertEquals(0, back.failed)
        assertEquals("picture", f.readText()); assertEquals("two", File(a, "Trip/day 2/b.txt").readText())
        assertEquals("the date comes back", 1_600_000_000_000, f.lastModified())
        assertTrue(vault.items.value.isEmpty()); assertEquals(0, dir.listFiles()!!.count { it.name.endsWith(".mfv") })
    }

    @Test fun nothingInTheFolderGivesAnythingAway() = runBlocking<Unit> {
        val f = put("salary.txt", "the secret number")
        vault.create("long password"); add(f)
        for (x in dir.listFiles()!!) { assertFalse(x.name, "salary" in x.name); assertFalse(x.name, String(x.readBytes(), Charsets.ISO_8859_1).let { "secret" in it || "salary" in it }) }
    }

    @Test fun cancellingOrFailingNeverTouchesTheOriginal() = runBlocking<Unit> {
        val f = put("a.bin", "x".repeat(2_000_000)); vault.create("long password")
        var n = 0
        assertEquals(ErrorCode.CANCELLED, add(f, cancelled = { ++n > 5 }).code)
        assertEquals(2_000_000L, f.length()); assertTrue(vault.items.value.isEmpty()); assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun anExistingFileIsNeverOverwrittenAndMissingPlacesAreReported() = runBlocking<Unit> {
        val f = put("Docs/a.txt", "mine"); vault.create("long password"); add(f)
        put("Docs/a.txt", "newer")
        assertEquals(1, restore().restored)
        assertEquals("newer", f.readText()); assertEquals(setOf("mine", "newer"), File(a, "Docs").listFiles()!!.map { it.readText() }.toSet())
        add(File(a, "Docs/a.txt")); File(a, "Docs").deleteRecursively()
        assertEquals(1, restore().noPlace); assertEquals("stays safe in the vault", 1, vault.items.value.size)
        val other = File(a, "Other").apply { mkdirs() }
        assertEquals(1, restore(other).restored); assertEquals("newer", File(other, "a.txt").readText())
    }

    @Test fun losingACopyOfTheKeyFileIsSurvivedAndHealed() = runBlocking<Unit> {
        vault.create("long password"); add(put("a.txt", "x")); vault.lock()
        File(dir, "keys.mfk").writeText("garbage"); File(dir, "keys.bak").delete()
        vault = fresh(); assertTrue(vault.unlock("long password")); assertEquals(1, vault.items.value.size)
        // The app is removed: its own copy goes with it, the folder stays.
        keyCopy.delete(); vault = fresh(); assertTrue(vault.unlock("long password")); assertTrue(keyCopy.isFile)
    }

    @Test fun lockingInTheMiddleOfAMoveKeepsTheOriginal() = runBlocking<Unit> {
        val f = put("a.bin", "x".repeat(3_000_000)); vault.create("long password")
        var n = 0
        add(f, cancelled = { if (++n == 6) vault.lock(); false })
        assertEquals(3_000_000L, f.length()); assertTrue(vault.items.value.isEmpty())
        assertTrue(vault.unlock("long password")); assertEquals(0, vault.items.value.size); assertEquals(0, vault.damaged.value)
    }

    @Test fun aReaderStopsWorkingWhenTheVaultLocks() = runBlocking<Unit> {
        vault.create("long password"); add(put("a.txt", "x".repeat(500_000)))
        val s = vault.stream(vault.items.value.first().id)!!
        assertTrue(s.read() >= 0); vault.lock()
        assertThrows(IOException::class.java) { s.readBytes() }
    }

    @Test fun damagedFilesAreCountedNotHidden() = runBlocking<Unit> {
        vault.create("long password"); add(put("a.txt", "x"), put("b.txt", "y"))
        dir.listFiles()!!.first { it.name.endsWith(".mfv") }.writeText("junk"); vault.lock()
        assertTrue(vault.unlock("long password")); assertEquals(1, vault.items.value.size); assertEquals(1, vault.damaged.value)
    }

    @Test fun passwordChangeAndSettingAside() = runBlocking<Unit> {
        vault.create("long password"); add(put("a.txt", "x"))
        assertTrue(vault.changePassword("another one")); vault.lock()
        assertFalse(vault.unlock("long password")); assertTrue(vault.unlock("another one"))
        val key = vault.exportKey()!!; vault.lock(); assertTrue(vault.unlockWithKey(key)); vault.lock()
        assertFalse("a key from another vault", vault.unlockWithKey(ByteArray(32)))
        assertTrue(vault.setAside()); assertEquals(Vault.State.NONE, vault.state.value)
        assertNotNull(vault.create("brand new one")); assertTrue(vault.items.value.isEmpty())
        val old = a.listFiles()!!.first { it.name.startsWith(Vault.DIR + "-old-") }
        val again = Vault(old, File(base, "x"), srcs, Kdf(64, 1)); assertTrue("the old vault still opens", again.unlock("another one")); assertEquals(1, again.items.value.size)
    }
}
