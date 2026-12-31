package net.iegy.mofile.util

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import net.iegy.mofile.R
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Opens the vault with a finger. The vault's key is locked with a key inside the phone's security chip, which gives it
 * back only after a real match, so there is nothing to skip. Adding a new finger to the phone turns this off by itself.
 */
class Fingerprint(private val app: Context, private val sp: SharedPreferences) {
    enum class Result { OK, CANCELLED, CHANGED, FAILED }

    /** The phone has a strong enough sensor with a finger enrolled. Android 9 and later. */
    fun available(): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> app.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        Build.VERSION.SDK_INT >= 29 -> @Suppress("DEPRECATION") (app.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)
        Build.VERSION.SDK_INT >= 28 -> app.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        else -> false
    }

    fun on(vaultId: String?): Boolean = vaultId != null && sp.getString("fpVault", null) == vaultId && sp.contains("fpKey") && available()

    fun off() {
        sp.edit().remove("fpVault").remove("fpKey").remove("fpIv").apply()
        runCatching { store().deleteEntry(ALIAS) }
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            .apply { if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG) }
            .build())
        generateKey()
    }

    /** Stores [key] behind the finger, and wipes the copy it was given. */
    fun turnOn(activity: Activity, vaultId: String, key: ByteArray, done: (Result) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { key.fill(0); done(Result.FAILED); return }
        val cipher = runCatching { Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, newKey()) } }.getOrNull()
        if (cipher == null) { key.fill(0); done(Result.FAILED); return }
        ask(activity, R.string.fp_turn_on, cipher) { c, r ->
            val sealed = if (c == null) null else runCatching { c.doFinal(key) }.getOrNull()
            key.fill(0)
            if (sealed == null || c == null) { off(); done(if (r == Result.OK) Result.FAILED else r); return@ask }
            sp.edit().putString("fpVault", vaultId).putString("fpKey", Base64.encodeToString(sealed, Base64.NO_WRAP)).putString("fpIv", Base64.encodeToString(c.iv, Base64.NO_WRAP)).apply()
            done(Result.OK)
        }
    }

    fun open(activity: Activity, done: (ByteArray?, Result) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { done(null, Result.FAILED); return }
        val cipher = try {
            val key = store().getKey(ALIAS, null) as? SecretKey ?: run { off(); done(null, Result.CHANGED); return }
            Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(sp.getString("fpIv", ""), Base64.NO_WRAP))) }
        } catch (_: KeyPermanentlyInvalidatedException) { off(); done(null, Result.CHANGED); return
        } catch (_: Exception) { done(null, Result.FAILED); return }
        ask(activity, R.string.fp_open, cipher) { c, r ->
            val key = if (c == null) null else runCatching { c.doFinal(Base64.decode(sp.getString("fpKey", ""), Base64.NO_WRAP)) }.getOrNull()
            done(key, if (key == null && r == Result.OK) Result.FAILED else r)
        }
    }

    @RequiresApi(28)
    private fun ask(activity: Activity, title: Int, cipher: Cipher, done: (Cipher?, Result) -> Unit) {
        val main = activity.mainExecutor
        BiometricPrompt.Builder(activity).setTitle(activity.getString(title))
            .setNegativeButton(activity.getString(R.string.fp_use_password), main) { _, _ -> done(null, Result.CANCELLED) }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), main, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(result.cryptoObject?.cipher, Result.OK)
                override fun onAuthenticationError(code: Int, text: CharSequence?) =
                    done(null, if (code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT || code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT || code == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE) Result.FAILED else Result.CANCELLED)
            })
    }

    private companion object { const val ALIAS = "mofile_vault"; const val MODE = "AES/GCM/NoPadding" }
}
