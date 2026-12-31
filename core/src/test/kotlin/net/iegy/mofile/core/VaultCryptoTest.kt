package net.iegy.mofile.core

import net.iegy.mofile.core.vault.Kdf
import net.iegy.mofile.core.vault.Recovery
import net.iegy.mofile.core.vault.VaultCrypto
import net.iegy.mofile.core.vault.VaultFormat
import net.iegy.mofile.core.vault.VaultKeys
import net.iegy.mofile.core.vault.VaultMeta
import net.iegy.mofile.core.vault.VaultReader
import net.iegy.mofile.core.vault.VaultWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.Random

class VaultCryptoTest {
    private val quick = Kdf(64, 1)
    private val meta = VaultMeta("صورة سرية.jpg", "رحلة/بحر", "image/jpeg", 1_700_000_000_000, 5, "local|/sdcard/DCIM")
    private val master = VaultCrypto.random(32)
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun write(data: ByteArray): File = File.createTempFile("vault", ".mfv").apply {
        deleteOnExit()
        // Odd write sizes, so pieces never line up with writes by luck.
        VaultWriter(master, meta, outputStream()).use { w -> var i = 0; while (i < data.size) { val n = minOf(7919, data.size - i); w.write(data, i, n); i += n } }
    }
    private fun open(f: File, key: ByteArray = master) = VaultReader(FileChannel.open(f.toPath()), key)

    /** Published test vectors: RFC 5869 case 1 (first 32 bytes) and the Argon2id vector of the reference program. */
    @Test fun matchesPublishedVectors() {
        assertArrayEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"),
            VaultCrypto.hkdf(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9")),
        )
        assertArrayEquals(
            hex("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7"),
            VaultCrypto.argon2("password".toByteArray(), "somesalt".toByteArray(), Kdf(65536, 2)),
        )
    }

    @Test fun everySizeComesBackWhole() {
        val p = VaultFormat.PIECE
        for (n in listOf(0, 1, 100, p - 1, p, p + 1, 2 * p, 3 * p + 77)) {
            val data = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }
            open(write(data)).use { r ->
                assertEquals(n.toLong(), r.size); assertEquals(meta, r.meta); r.verifyEnd()
                assertArrayEquals("size $n", data, r.stream().readBytes())
            }
        }
    }

    @Test fun readsFromTheMiddle() {
        val data = ByteArray(300_000).also { Random(1).nextBytes(it) }
        open(write(data)).use { r ->
            val rnd = Random(2)
            repeat(300) {
                val at = rnd.nextInt(data.size); val len = 1 + rnd.nextInt(90_000); val b = ByteArray(len)
                val n = r.read(at.toLong(), b, 0, len)
                assertEquals(minOf(len, data.size - at), n)
                assertArrayEquals(data.copyOfRange(at, at + n), b.copyOf(n))
            }
            assertEquals(-1, r.read(300_000, ByteArray(1), 0, 1))
        }
    }

    @Test fun nothingReadableIsLeftInTheFile() {
        val f = write("كلام سري جدا ".repeat(500).toByteArray())
        val raw = String(f.readBytes(), Charsets.ISO_8859_1)
        for (s in listOf("سري", "صورة", "رحلة", "DCIM", "jpeg")) assertFalse(s, raw.contains(String(s.toByteArray(), Charsets.ISO_8859_1)))
        assertFalse("the same file twice looks different", write(ByteArray(10)).readBytes().contentEquals(write(ByteArray(10)).readBytes()))
    }

    @Test fun anyChangeIsNoticed() {
        val p = VaultFormat.PIECE; val data = ByteArray(3 * p)
        fun damaged(change: (RandomAccessFile) -> Unit) {
            val f = write(data); RandomAccessFile(f, "rw").use(change)
            assertThrows(IOException::class.java) { open(f).use { it.stream().readBytes() } }
        }
        damaged { it.seek(it.length() - 1); val b = it.read(); it.seek(it.length() - 1); it.write(b xor 1) }
        damaged { it.seek(50); val b = it.read(); it.seek(50); it.write(b xor 1) } // the name
        damaged { it.setLength(it.length() - (p + 16)) } // a whole piece missing at the end
        damaged { it.setLength(it.length() - 5) }
        damaged { r -> // two pieces swapped
            val s = r.length() - 3L * (p + 16); val a = ByteArray(p + 16); val b = ByteArray(p + 16)
            r.seek(s); r.readFully(a); r.readFully(b); r.seek(s); r.write(b); r.write(a)
        }
        assertThrows(IOException::class.java) { open(write(data), VaultCrypto.random(32)) }
    }

    @Test fun passwordAndRecoveryKeyBothOpenTheVault() {
        val c = VaultKeys.create("كلمة سر ٢٠٢٦", quick)
        val k = VaultKeys.decode(c.keys.encode())!!
        assertArrayEquals(c.master, k.unlock("كلمة سر ٢٠٢٦"))
        assertArrayEquals("digits from another keyboard", c.master, k.unlock("كلمة سر 2026"))
        assertNull(k.unlock("كلمة سر 2027")); assertNull(k.unlock(""))
        assertEquals(39, c.recovery.length)
        assertArrayEquals(c.master, k.unlockWithRecovery(c.recovery))
        assertArrayEquals("as people type it", c.master, k.unlockWithRecovery(" " + c.recovery.lowercase().replace('-', ' ').replace('0', 'o').replace('1', 'l')))
        assertNull(k.unlockWithRecovery(c.recovery.dropLast(1))); assertNull(k.unlockWithRecovery(Recovery.format(VaultCrypto.random(20))))
    }

    @Test fun changingThePasswordRetiresTheOldOne() {
        val c = VaultKeys.create("old password", quick)
        val k = c.keys.withPassword(c.master, "new password", quick)
        assertNull(k.unlock("old password")); assertArrayEquals(c.master, k.unlock("new password"))
        assertArrayEquals("the recovery key still works", c.master, k.unlockWithRecovery(c.recovery))
        val (k2, code) = k.withNewRecovery(c.master)
        assertThrows("never locked with a key that is not its own", IllegalArgumentException::class.java) { k.withPassword(ByteArray(32), "x", quick) }
        assertNull(k2.unlockWithRecovery(c.recovery)); assertArrayEquals(c.master, k2.unlockWithRecovery(code))
    }

    @Test fun damagedKeyFileIsRefused() {
        val b = VaultKeys.create("password", quick).keys.encode()
        assertNull(VaultKeys.decode(b.copyOf(b.size - 1))); assertNull(VaultKeys.decode(ByteArray(0)))
        for (i in b.indices step 7) assertNull(VaultKeys.decode(b.clone().also { it[i] = (it[i] + 1).toByte() }))
        assertTrue(VaultKeys.decode(b) != null)
    }
}
