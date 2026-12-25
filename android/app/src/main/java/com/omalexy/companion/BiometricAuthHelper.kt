package com.omalexy.companion

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.ContextCompat
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object BiometricAuthHelper {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "omalexy_pam_bio_key"
    private const val PREFS = "omalexy_bio_prefs"

    fun isAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return false
            val res = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            return res == BiometricManager.BIOMETRIC_SUCCESS
        }
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
    }

    fun isEnrolledForHost(context: Context, hostKey: String): Boolean {
        if (hostKey.isBlank()) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !prefs.getString("enc_$hostKey", null).isNullOrEmpty() &&
            !prefs.getString("iv_$hostKey", null).isNullOrEmpty()
    }

    fun isPasswordVerifiedForHost(context: Context, hostKey: String): Boolean {
        if (hostKey.isBlank()) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("pw_verified_$hostKey", false)
    }

    fun markPasswordVerifiedForHost(context: Context, hostKey: String) {
        if (hostKey.isBlank()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("pw_verified_$hostKey", true)
            .apply()
    }

    fun clearEnrollment(context: Context, hostKey: String) {
        if (hostKey.isBlank()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("enc_$hostKey")
            .remove("iv_$hostKey")
            .remove("pw_verified_$hostKey")
            .apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        kg.init(builder.build())
        return kg.generateKey()
    }

    private fun deleteKeyAndData(context: Context) {
        try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun enrollPassword(
        activity: Activity,
        hostKey: String,
        password: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        if (hostKey.isBlank()) {
            onResult(false, "Missing host identity")
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(hostKey.toByteArray(Charsets.UTF_8))
            showPrompt(
                activity = activity,
                title = "Enable Fingerprint Unlock",
                subtitle = "Touch fingerprint sensor to securely save unlock for this laptop",
                cipher = cipher,
                onSuccess = { authedCipher ->
                    try {
                        val enc = authedCipher.doFinal(password.toByteArray(Charsets.UTF_8))
                        val iv = authedCipher.iv
                        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString("enc_$hostKey", Base64.encodeToString(enc, Base64.NO_WRAP))
                            .putString("iv_$hostKey", Base64.encodeToString(iv, Base64.NO_WRAP))
                            .putBoolean("pw_verified_$hostKey", true)
                            .apply()
                        onResult(true, null)
                    } catch (e: Exception) {
                        onResult(false, e.message ?: "Encryption failed")
                    }
                },
                onError = { msg -> onResult(false, msg) }
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteKeyAndData(activity)
            onResult(false, e.message ?: "Biometric key invalidated")
        } catch (e: GeneralSecurityException) {
            clearEnrollment(activity, hostKey)
            onResult(false, e.message ?: "Biometric key unavailable")
        } catch (e: Exception) {
            onResult(false, e.message ?: "Biometric prompt unavailable")
        }
    }

    fun decryptPassword(
        activity: Activity,
        hostKey: String,
        title: String,
        subtitle: String,
        onResult: (String?, String?) -> Unit
    ) {
        if (hostKey.isBlank()) {
            onResult(null, "Missing host identity")
            return
        }
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encB64 = prefs.getString("enc_$hostKey", null)
        val ivB64 = prefs.getString("iv_$hostKey", null)
        if (encB64.isNullOrEmpty() || ivB64.isNullOrEmpty()) {
            onResult(null, "Fingerprint unlock not set up yet")
            return
        }
        try {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val enc = Base64.decode(encB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(hostKey.toByteArray(Charsets.UTF_8))
            showPrompt(
                activity = activity,
                title = title,
                subtitle = subtitle,
                cipher = cipher,
                onSuccess = { authedCipher ->
                    try {
                        val plain = String(authedCipher.doFinal(enc), Charsets.UTF_8)
                        onResult(plain, null)
                    } catch (e: Exception) {
                        clearEnrollment(activity, hostKey)
                        onResult(null, "Fingerprint binding changed; unlock once with password to re-enable")
                    }
                },
                onError = { msg -> onResult(null, msg) }
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteKeyAndData(activity)
            onResult(null, "Biometrics changed; unlock once with password to re-enable")
        } catch (e: GeneralSecurityException) {
            clearEnrollment(activity, hostKey)
            onResult(null, "Fingerprint key reset; unlock once with password to re-enable")
        } catch (e: Exception) {
            onResult(null, e.message ?: "Biometric prompt unavailable")
        }
    }

    fun verifyDeviceOwner(
        activity: Activity,
        title: String,
        subtitle: String,
        onResult: (Boolean, String?) -> Unit,
    ) {
        try {
            val executor = ContextCompat.getMainExecutor(activity)
            val builder = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            } else {
                builder.setNegativeButton("Cancel", executor) { _, _ -> onResult(false, "Cancelled") }
            }

            val prompt = builder.build()
            val cancel = CancellationSignal()
            prompt.authenticate(
                cancel,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onResult(true, null)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        onResult(false, errString.toString())
                    }
                }
            )
        } catch (e: Exception) {
            onResult(false, e.message ?: "Biometric prompt unavailable")
        }
    }

    private fun showPrompt(
        activity: Activity,
        title: String,
        subtitle: String,
        cipher: Cipher,
        onSuccess: (Cipher) -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton("Cancel", executor) { _, _ -> onError("Cancelled") }
            .build()

        val cancel = CancellationSignal()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            cancel,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authed = result.cryptoObject?.cipher
                    if (authed != null) onSuccess(authed)
                    else onError("Missing cipher")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )
    }
}
