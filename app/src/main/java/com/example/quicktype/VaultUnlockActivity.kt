package com.example.quicktype

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.security.keystore.UserNotAuthenticatedException
import android.widget.Toast

/**
 * Asks for fingerprint or screen lock, then opens the [Vault]. A keyboard can't show this prompt
 * itself, so the keyboard (and [VaultActivity]) start this see-through screen for it.
 * Finishes with RESULT_OK once [Vault.unlockedEntries] is available.
 */
class VaultUnlockActivity : Activity() {

    private val cancel = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Vault.deviceSecure(this)) {
            fail("Set a screen lock (PIN, pattern or password) in Android settings first")
            return
        }
        // Always ask, even if the key is still usable from an earlier unlock (or from unlocking
        // the phone itself): opening the vault must take a fingerprint or PIN every time.
        if (Build.VERSION.SDK_INT >= 29) showBiometricPrompt() else showDeviceCredential()
    }

    /** Opens the vault right after a successful prompt. Returns true when this screen is done. */
    private fun tryOpen(quiet: Boolean): Boolean = try {
        Vault.open(this)
        Vault.pendingSave?.let {
            Vault.pendingSave = null
            Vault.addOrUpdate(this, it)
            Toast.makeText(this, "Saved to your vault", Toast.LENGTH_SHORT).show()
        }
        setResult(RESULT_OK)
        finish()
        true
    } catch (e: UserNotAuthenticatedException) {
        if (!quiet) fail("Unlock with your fingerprint or screen lock")
        !quiet
    } catch (e: Exception) {
        // KeyPermanentlyInvalidatedException: the screen lock was removed, so the key is gone.
        fail("The vault can't be opened: ${e.javaClass.simpleName}")
        true
    }

    @android.annotation.TargetApi(29) // only called on Android 10 and up, see onCreate
    private fun showBiometricPrompt() {
        val builder = BiometricPrompt.Builder(this)
            .setTitle("Unlock your vault")
            .setSubtitle("QuickType passwords")
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        builder.build().authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                tryOpen(quiet = false)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                fail(null)
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun showDeviceCredential() {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val intent = km.createConfirmDeviceCredentialIntent("Unlock your vault", "QuickType passwords")
            ?: return fail("Set a screen lock in Android settings first")
        startActivityForResult(intent, REQUEST_CREDENTIAL)
    }

    @Deprecated("Only used below Android 10")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CREDENTIAL) return
        if (resultCode == RESULT_OK) tryOpen(quiet = false) else fail(null)
    }

    private fun fail(message: String?) {
        Vault.keyboardWantsList = false
        Vault.pendingSave = null
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        setResult(RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        cancel.cancel()
        super.onDestroy()
    }

    private companion object {
        const val REQUEST_CREDENTIAL = 1
    }
}
