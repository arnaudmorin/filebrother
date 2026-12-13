package fr.filebrother.security

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fingerprint lock. The app starts locked, and locks again when it comes back after
 * more than [GRACE_MS] in the background (short trips to the file picker or the share
 * sheet don't count). Whether the lock is enabled is a user setting; see Prefs.
 */
class AppLock(private val context: Context) {
    private val _locked = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val _available = MutableStateFlow(checkAvailable())
    /** False when the phone has neither a fingerprint nor a screen lock set up. */
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private var backgroundedAt = 0L

    fun onBackground() {
        backgroundedAt = SystemClock.elapsedRealtime()
    }

    fun onForeground() {
        _available.value = checkAvailable()
        if (backgroundedAt != 0L && SystemClock.elapsedRealtime() - backgroundedAt > GRACE_MS) _locked.value = true
        backgroundedAt = 0L
    }

    /** Shows the system prompt; [onResult] gets true on success. */
    fun authenticate(activity: FragmentActivity, title: String, onResult: (Boolean) -> Unit) {
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    _locked.value = false
                    onResult(true)
                }

                // Called for cancel, too many attempts, etc. A single unrecognised
                // finger goes to onAuthenticationFailed and the prompt stays open.
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle("Use your fingerprint, or your phone's PIN")
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
        )
    }

    private fun checkAvailable() =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    companion object {
        // BIOMETRIC_STRONG can't be combined with DEVICE_CREDENTIAL on Android 10, and
        // weak is enough to gate the UI (the session token is protected separately).
        const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        const val GRACE_MS = 60_000L
    }
}
