package net.iegy.mofile.core.vault

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Standard building blocks only: AES-256-GCM, HKDF-SHA256 and Argon2id. Nothing here is home-made. */
object VaultCrypto {
    const val KEY_BYTES = 32
    const val TAG_BYTES = 16
    const val NONCE_BYTES = 12
    private val rng = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    /** One output block of HKDF (RFC 5869), which is exactly one 256-bit key. */
    fun hkdf(key: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        fun mac(k: ByteArray, vararg parts: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); parts.forEach { update(it) }; doFinal() }
        return mac(mac(salt, key), info, byteArrayOf(1))
    }

    fun hkdf(key: ByteArray, salt: ByteArray, info: String) = hkdf(key, salt, info.toByteArray())

    fun gcm(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce)) }

    /** Nonce followed by the sealed bytes. The nonce is random, so use this only for a handful of messages per key. */
    fun seal(key: ByteArray, plain: ByteArray, bound: ByteArray): ByteArray {
        val nonce = random(NONCE_BYTES)
        return nonce + gcm(Cipher.ENCRYPT_MODE, key, nonce).run { updateAAD(bound); doFinal(plain) }
    }

    /** Null when the key is wrong or a single bit was changed. */
    fun open(key: ByteArray, sealed: ByteArray, bound: ByteArray): ByteArray? {
        if (sealed.size < NONCE_BYTES + TAG_BYTES) return null
        return try {
            gcm(Cipher.DECRYPT_MODE, key, sealed.copyOf(NONCE_BYTES)).run { updateAAD(bound); doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES) }
        } catch (_: GeneralSecurityException) { null }
    }

    /** Slow and memory-hungry on purpose: every guess at the password costs an attacker the same. */
    fun argon2(password: ByteArray, salt: ByteArray, kdf: Kdf): ByteArray {
        val out = ByteArray(KEY_BYTES)
        Argon2BytesGenerator().apply {
            init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(kdf.memoryKb).withIterations(kdf.passes).withParallelism(1).withSalt(salt).build())
        }.generateBytes(password, out)
        return out
    }
}

/** Cost of one password guess. Stored with the vault, so it can be raised later without breaking old vaults. */
data class Kdf(val memoryKb: Int = 32 * 1024, val passes: Int = 4)
