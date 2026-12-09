/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.app.Dialog
import android.content.DialogInterface
import android.text.Editable
import android.text.InputType
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.zhanghai.android.files.R
import java.nio.ByteBuffer
import java.nio.CharBuffer

/** Unlocking, passwords and the fingerprint, as dialogs over a vault screen. */
object VaultAuth {
    /** Vault dialogs are kept out of screenshots and the recents preview too. */
    fun <D : Dialog> D.secure(): D {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        return this
    }

    /** Runs [work] off the main thread, then [onResult] on it (unless the screen is gone). */
    fun <T> background(activity: FragmentActivity, work: () -> T, onResult: (T) -> Unit) {
        Thread({
            val result = work()
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) onResult(result)
            }
        }, "om-vault").start()
    }

    /** UTF-8 bytes of the typed text; the field is cleared. */
    private fun takeSecret(text: Editable?): ByteArray {
        val chars = CharArray(text?.length ?: 0)
        if (text != null) android.text.TextUtils.getChars(text, 0, chars.size, chars, 0)
        text?.clear()
        val buffer: ByteBuffer = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        chars.fill('\u0000')
        if (buffer.hasArray()) buffer.array().fill(0)
        return bytes
    }

    private fun passwordField(activity: FragmentActivity, hint: Int): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(activity)
        layout.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        layout.hint = activity.getString(hint)
        val edit = TextInputEditText(layout.context)
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        edit.isSingleLine = true
        layout.addView(edit)
        return layout to edit
    }

    /**
     * Asks for a password or PIN; with [confirm] twice (a new one, at least 4 characters).
     * [onResult] gets its bytes (wiped by the native side once used) or null when cancelled.
     */
    fun askPassword(
        activity: FragmentActivity,
        title: Int,
        confirm: Boolean,
        onResult: (ByteArray?) -> Unit
    ) {
        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad / 2, pad, 0)
        val (firstLayout, first) = passwordField(activity, R.string.om_vault_auth_password)
        box.addView(firstLayout)
        val second = if (confirm) {
            val (l, e) = passwordField(activity, R.string.om_vault_password_repeat)
            box.addView(l)
            e
        } else {
            null
        }
        var answered = false
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener {
                if (!answered) {
                    answered = true
                    first.text?.clear()
                    second?.text?.clear()
                    onResult(null)
                }
            }
            .create()
            .secure()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val a = first.text?.toString().orEmpty()
                if (confirm) {
                    if (a.length < 4) {
                        firstLayout.error = activity.getString(R.string.om_vault_password_short)
                        return@setOnClickListener
                    }
                    if (a != second!!.text?.toString()) {
                        firstLayout.error = activity.getString(R.string.om_vault_password_mismatch)
                        return@setOnClickListener
                    }
                } else if (a.isEmpty()) {
                    return@setOnClickListener
                }
                answered = true
                val secret = takeSecret(first.text)
                second?.text?.clear()
                dialog.dismiss()
                onResult(secret)
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        first.requestFocus()
    }

    /** A modal "Working…" while Argon2id runs. */
    fun progress(activity: FragmentActivity): Dialog =
        MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.om_vault_working)
            .setCancelable(false)
            .create()
            .secure()
            .also { it.show() }

    fun errorText(activity: FragmentActivity, code: Int): String = when (code) {
        OmVaultNative.Code.WRONG_SECRET -> activity.getString(R.string.om_vault_wrong_password)
        OmVaultNative.Code.CORRUPT -> activity.getString(R.string.om_vault_damaged)
        else -> activity.getString(R.string.om_vault_error, code)
    }

    /** Unlocks with whatever the vault is set to; [onDone] true once unlocked. */
    fun unlock(activity: FragmentActivity, onDone: (Boolean) -> Unit) {
        if (VaultSession.isUnlocked) {
            onDone(true)
            return
        }
        when (VaultConfig.authMode(activity)) {
            VaultConfig.AuthMode.PASSWORD -> unlockWithPassword(activity, onDone)
            VaultConfig.AuthMode.BIOMETRIC -> unlockWithFingerprint(activity, false, onDone)
            VaultConfig.AuthMode.BOTH -> unlockWithFingerprint(activity, true, onDone)
        }
    }

    fun unlockWithPassword(activity: FragmentActivity, onDone: (Boolean) -> Unit) {
        askPassword(activity, R.string.om_vault_unlock, false) { secret ->
            if (secret == null) {
                onDone(false)
                return@askPassword
            }
            val wait = progress(activity)
            background(activity, { VaultSession.unlock(activity, secret) }) { code ->
                wait.dismiss()
                if (code == OmVaultNative.Code.OK) {
                    onDone(true)
                } else {
                    Toast.makeText(activity, errorText(activity, code), Toast.LENGTH_SHORT).show()
                    if (code == OmVaultNative.Code.WRONG_SECRET) {
                        unlockWithPassword(activity, onDone)
                    } else {
                        onDone(false)
                    }
                }
            }
        }
    }

    private fun promptInfo(activity: FragmentActivity, subtitle: Int?, negative: Int): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.om_vault_unlock))
            .apply { if (subtitle != null) setSubtitle(activity.getString(subtitle)) }
            .setNegativeButtonText(activity.getString(negative))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

    private fun unlockWithFingerprint(activity: FragmentActivity, passwordFallback: Boolean, onDone: (Boolean) -> Unit) {
        val blob = VaultConfig.biometricBlob(activity)
        val cipher = blob?.let { runCatching { VaultBiometric.decryptCipher(it.first) }.getOrNull() }
        if (blob == null || cipher == null) {
            Toast.makeText(activity, R.string.om_vault_biometric_lost, Toast.LENGTH_LONG).show()
            if (passwordFallback) unlockWithPassword(activity, onDone) else onDone(false)
            return
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val key = runCatching { result.cryptoObject?.cipher?.doFinal(blob.second) }.getOrNull()
                    if (key == null) {
                        Toast.makeText(activity, R.string.om_vault_biometric_lost, Toast.LENGTH_LONG).show()
                        if (passwordFallback) unlockWithPassword(activity, onDone) else onDone(false)
                        return
                    }
                    background(activity, { VaultSession.unlockWithKey(activity, key) }) { code ->
                        if (code == OmVaultNative.Code.OK) {
                            onDone(true)
                        } else {
                            Toast.makeText(activity, errorText(activity, code), Toast.LENGTH_SHORT).show()
                            if (passwordFallback) unlockWithPassword(activity, onDone) else onDone(false)
                        }
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (passwordFallback && errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_CANCELED) {
                        unlockWithPassword(activity, onDone)
                    } else {
                        onDone(false)
                    }
                }
            })
        prompt.authenticate(
            promptInfo(activity, null, if (passwordFallback) R.string.om_vault_use_password else android.R.string.cancel),
            BiometricPrompt.CryptoObject(cipher)
        )
    }

    /** Seals the unlocked vault's master key with the fingerprint. */
    fun enrollFingerprint(activity: FragmentActivity, onDone: (Boolean) -> Unit) {
        if (!VaultBiometric.isAvailable(activity)) {
            Toast.makeText(activity, R.string.om_vault_biometric_unavailable, Toast.LENGTH_LONG).show()
            onDone(false)
            return
        }
        val cipher = runCatching { VaultBiometric.encryptCipher() }.getOrElse {
            android.util.Log.w("OMVault", "fingerprint key not created", it)
            Toast.makeText(activity, activity.getString(R.string.om_vault_biometric_failed, it.toString()), Toast.LENGTH_LONG).show()
            onDone(false)
            return
        }
        // Taken now: if the system's fingerprint screen stops this one, the vault locks meanwhile
        // and the key would be gone by the time the finger is read. Wiped whatever the outcome.
        val key = VaultSession.masterKey()
        if (key == null) {
            android.util.Log.w("OMVault", "fingerprint enroll: vault locked")
            Toast.makeText(activity, activity.getString(R.string.om_vault_biometric_failed, "vault locked"), Toast.LENGTH_LONG).show()
            onDone(false)
            return
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    val sealedResult = if (c != null) runCatching { c.doFinal(key) } else null
                    key.fill(0)
                    val sealed = sealedResult?.getOrNull()
                    if (c == null || sealed == null) {
                        // Say why instead of failing silently (owner report: fingerprint setup failed).
                        val why = when {
                            c == null -> "no cipher"
                            else -> sealedResult?.exceptionOrNull()?.toString() ?: "?"
                        }
                        android.util.Log.w("OMVault", "fingerprint enroll failed: $why", sealedResult?.exceptionOrNull())
                        Toast.makeText(activity, activity.getString(R.string.om_vault_biometric_failed, why), Toast.LENGTH_LONG).show()
                        onDone(false)
                        return
                    }
                    VaultConfig.setBiometricBlob(activity, c.iv, sealed)
                    onDone(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    android.util.Log.w("OMVault", "fingerprint enroll error $errorCode: $errString")
                    key.fill(0)
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_CANCELED) {
                        Toast.makeText(activity, activity.getString(R.string.om_vault_biometric_failed, errString), Toast.LENGTH_LONG).show()
                    }
                    onDone(false)
                }
            })
        prompt.authenticate(
            promptInfo(activity, R.string.om_vault_enroll_biometric, android.R.string.cancel),
            BiometricPrompt.CryptoObject(cipher)
        )
    }
}
