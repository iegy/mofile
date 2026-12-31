package net.iegy.mofile.core.vault

import net.iegy.mofile.core.search.ArabicNormalizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.text.Normalizer
import java.util.zip.CRC32

/**
 * The vault's key file. One random master key protects every file; the key file holds it twice, locked once with the
 * password and once with the recovery key. Neither is stored anywhere, so losing both loses the files.
 */
class VaultKeys private constructor(
    val vaultId: ByteArray, private val kdf: Kdf,
    private val passSalt: ByteArray, private val passSlot: ByteArray,
    private val recSalt: ByteArray, private val recSlot: ByteArray,
    /** Nothing, sealed with the master key: tells a right key from a wrong one. */
    private val check: ByteArray,
) {
    class Created(val keys: VaultKeys, val master: ByteArray, val recovery: String)

    private fun bound(slot: String) = "MoFile vault $slot".toByteArray() + vaultId

    /** The master key, or null for a wrong password. Takes about a second by design. */
    fun unlock(password: String): ByteArray? = VaultCrypto.open(VaultCrypto.argon2(clean(password), passSalt, kdf), passSlot, bound("password"))

    /** Whether [master] is this vault's key. Writing a slot for any other key would lock everything for good. */
    fun accepts(master: ByteArray): Boolean = VaultCrypto.open(master, check, bound("check")) != null

    fun unlockWithRecovery(code: String): ByteArray? {
        val raw = Recovery.parse(code) ?: return null
        return VaultCrypto.open(VaultCrypto.hkdf(raw, recSalt, "recovery"), recSlot, bound("recovery"))
    }

    fun withPassword(master: ByteArray, password: String, kdf: Kdf = Kdf()): VaultKeys {
        require(accepts(master))
        val salt = VaultCrypto.random(16)
        return VaultKeys(vaultId, kdf, salt, VaultCrypto.seal(VaultCrypto.argon2(clean(password), salt, kdf), master, bound("password")), recSalt, recSlot, check)
    }

    /** A fresh recovery key; the old one stops working. */
    fun withNewRecovery(master: ByteArray): Pair<VaultKeys, String> {
        require(accepts(master))
        val raw = VaultCrypto.random(Recovery.BYTES)
        val salt = VaultCrypto.random(16)
        return VaultKeys(vaultId, kdf, passSalt, passSlot, salt, VaultCrypto.seal(VaultCrypto.hkdf(raw, salt, "recovery"), master, bound("recovery")), check) to Recovery.format(raw)
    }

    fun encode(): ByteArray {
        val body = ByteArrayOutputStream().also { o ->
            DataOutputStream(o).run {
                write(MAGIC); write(vaultId); writeInt(kdf.memoryKb); writeInt(kdf.passes)
                for (part in listOf(passSalt, passSlot, recSalt, recSlot, check)) { writeShort(part.size); write(part) }
            }
        }.toByteArray()
        return ByteArrayOutputStream().also { o -> DataOutputStream(o).run { write(body); writeLong(crc(body)) } }.toByteArray()
    }

    companion object {
        private val MAGIC = "MFK1".toByteArray()
        private const val MAX = 4096
        private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value

        /** The same password whichever keyboard it is typed on: ٣ and 3 are one digit, and é is one letter however it was made. */
        private fun clean(p: String) = Normalizer.normalize(ArabicNormalizer.asciiDigits(p), Normalizer.Form.NFC).toByteArray()

        fun create(password: String, kdf: Kdf = Kdf()): Created {
            val master = VaultCrypto.random(VaultCrypto.KEY_BYTES)
            val id = VaultCrypto.random(16)
            val none = ByteArray(0)
            val empty = VaultKeys(id, kdf, none, none, none, none, VaultCrypto.seal(master, none, "MoFile vault check".toByteArray() + id))
            val (keys, code) = empty.withPassword(master, password, kdf).withNewRecovery(master)
            return Created(keys, master, code)
        }

        /** Null when the bytes are not a whole, undamaged key file. */
        fun decode(b: ByteArray): VaultKeys? = runCatching {
            if (b.size !in 40..MAX) return null
            val body = b.copyOf(b.size - 8)
            DataInputStream(ByteArrayInputStream(b)).run {
                fun bytes(n: Int) = ByteArray(n).also { readFully(it) }
                fun part() = bytes(readUnsignedShort())
                if (!bytes(4).contentEquals(MAGIC)) return null
                val keys = VaultKeys(bytes(16), Kdf(readInt(), readInt()), part(), part(), part(), part(), part())
                if (readLong() != crc(body) || keys.kdf.memoryKb !in 8..1024 * 1024 || keys.kdf.passes !in 1..100) return null
                keys
            }
        }.getOrNull()
    }
}

/** The recovery key as people see it: eight groups of four, without letters that look like digits. */
object Recovery {
    const val BYTES = 20
    private const val ABC = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun format(raw: ByteArray): String {
        var bits = 0L; var n = 0
        val s = StringBuilder()
        for (b in raw) {
            bits = (bits shl 8) or (b.toLong() and 0xff); n += 8
            while (n >= 5) { n -= 5; s.append(ABC[((bits shr n) and 31).toInt()]) }
        }
        return s.chunked(4).joinToString("-")
    }

    fun parse(code: String): ByteArray? {
        val s = ArabicNormalizer.asciiDigits(code).uppercase().filter { it.isLetterOrDigit() }.map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
        if (s.size != BYTES * 8 / 5) return null
        val out = ByteArray(BYTES)
        var bits = 0L; var n = 0; var i = 0
        for (c in s) {
            val v = ABC.indexOf(c)
            if (v < 0) return null
            bits = (bits shl 5) or v.toLong(); n += 5
            if (n >= 8) { n -= 8; out[i++] = (bits shr n).toByte() }
        }
        return out
    }
}
