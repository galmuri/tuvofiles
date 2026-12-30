package me.zhanghai.android.files.remote

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity

/**
 * Has the user prove who they are with a fingerprint or the screen lock of the phone, and unlocks
 * remote servers then.
 */
class RemoteUnlockActivity : AppActivity() {
    private var requestId = 0

    private lateinit var keys: Set<String>

    private var forRead = false

    private var cancellationSignal: CancellationSignal? = null

    private var isAskingScreenLock = false

    private val screenLockLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            done(it.resultCode == Activity.RESULT_OK)
        }

    private val keyguardManager: KeyguardManager
        get() = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    private val promptTitle: String
        get() = getString(R.string.remote_unlock_title)

    private val serverNames: String
        get() = keys.joinToString(", ") { RemoteGuard.getServerName(this, it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestId = intent.getIntExtra(EXTRA_REQUEST_ID, 0)
        keys = intent.getStringArrayListExtra(EXTRA_KEYS).orEmpty().toSet()
        forRead = intent.getBooleanExtra(EXTRA_FOR_READ, false)
        // Nobody is waiting any more if the app was restarted in between.
        if (keys.isEmpty() || !RemoteUnlock.isRequested(requestId)) {
            finish()
            return
        }
        isAskingScreenLock = savedInstanceState?.getBoolean(STATE_ASKING_SCREEN_LOCK) ?: false
        // The answer of the screen lock still arrives after this screen is restored.
        if (isAskingScreenLock) {
            return
        }
        when {
            !keyguardManager.isDeviceSecure -> confirmWithoutScreenLock()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> askFingerprint()
            else -> askScreenLock()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(STATE_ASKING_SCREEN_LOCK, isAskingScreenLock)
    }

    override fun onDestroy() {
        super.onDestroy()

        if (isFinishing) {
            cancellationSignal?.cancel()
            // Does nothing if the answer has been given already.
            RemoteUnlock.complete(requestId, false)
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun askFingerprint() {
        val executor = ContextCompat.getMainExecutor(this)
        val builder = BiometricPrompt.Builder(this)
            .setTitle(promptTitle)
            .setSubtitle(serverNames)
        // The other way in, for when the fingerprint isn't recognized.
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
                        or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            else ->
                builder.setNegativeButton(
                    getString(R.string.remote_unlock_use_screen_lock), executor
                ) { _, _ -> askScreenLock() }
        }
        val signal = CancellationSignal()
        cancellationSignal = signal
        builder.build().authenticate(
            signal, executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    done(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                        BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> {
                            if (!isAskingScreenLock) {
                                done(false)
                            }
                        }
                        // Too many wrong tries, no sensor, no fingerprint and the like.
                        else -> askScreenLock()
                    }
                }
            }
        )
    }

    private fun askScreenLock() {
        if (isAskingScreenLock || isFinishing) {
            return
        }
        @Suppress("DEPRECATION")
        val intent = keyguardManager.createConfirmDeviceCredentialIntent(promptTitle, serverNames)
        if (intent == null) {
            confirmWithoutScreenLock()
            return
        }
        isAskingScreenLock = true
        screenLockLauncher.launch(intent)
    }

    private fun confirmWithoutScreenLock() {
        MaterialAlertDialogBuilder(this)
            .setTitle(promptTitle)
            .setMessage(getString(R.string.remote_unlock_no_screen_lock_format, serverNames))
            .setPositiveButton(R.string.remote_unlock_confirm) { _, _ -> done(true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> done(false) }
            .setOnCancelListener { done(false) }
            .show()
    }

    private fun done(isUnlocked: Boolean) {
        if (isUnlocked) {
            if (forRead) RemoteGuard.unlockRead(keys) else RemoteGuard.unlock(keys)
        }
        RemoteUnlock.complete(requestId, isUnlocked)
        finish()
    }

    companion object {
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val EXTRA_KEYS = "keys"
        private const val EXTRA_FOR_READ = "for_read"
        private const val STATE_ASKING_SCREEN_LOCK = "asking_screen_lock"

        fun createIntent(
            context: Context,
            requestId: Int,
            keys: Set<String>,
            forRead: Boolean = false
        ): Intent =
            Intent(context, RemoteUnlockActivity::class.java)
                .putExtra(EXTRA_REQUEST_ID, requestId)
                .putExtra(EXTRA_FOR_READ, forRead)
                .putStringArrayListExtra(EXTRA_KEYS, ArrayList(keys))
    }
}
