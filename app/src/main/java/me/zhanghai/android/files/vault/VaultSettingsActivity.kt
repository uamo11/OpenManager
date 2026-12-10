/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.commit
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.vault.VaultAuth.secure
import java.io.File
import java.security.SecureRandom

/**
 * VAULT SETTINGS, reached only by holding Settings › Information for 7 seconds: set-up, unlock
 * method, the secret entries, import options. Asks to unlock first when a vault exists.
 */
class VaultSettingsActivity : VaultBaseActivity() {
    private var authorizing = false
    private lateinit var container: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.vault_settings_activity)
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.om_vault_settings_title)
        container = findViewById(R.id.vaultSettingsContainer)
        if (!VaultConfig.isEngineAvailable) {
            Toast.makeText(this, R.string.om_vault_unavailable, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        if (!VaultConfig.isSetUp(this) || VaultSession.isUnlocked) {
            showSettings()
            return
        }
        container.visibility = View.INVISIBLE
        if (authorizing) return
        authorizing = true
        VaultAuth.unlock(this) { ok ->
            authorizing = false
            if (ok) showSettings() else finish()
        }
    }

    private fun showSettings() {
        container.visibility = View.VISIBLE
        val existing = supportFragmentManager.findFragmentById(R.id.vaultSettingsContainer) as? VaultSettingsFragment
        if (existing == null) {
            supportFragmentManager.commit { replace(R.id.vaultSettingsContainer, VaultSettingsFragment()) }
        } else {
            existing.rebuild()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}

class VaultSettingsFragment : PreferenceFragmentCompat() {
    private val hostActivity: FragmentActivity
        get() = requireActivity()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = VaultConfig.PREFS
        VaultConfig.resetCompressDefaultOnce(requireContext())
        rebuild()
    }

    fun rebuild() {
        if (!isAdded) return
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen

        fun pref(title: Int, summary: CharSequence? = null, onClick: () -> Unit) =
            Preference(ctx).apply {
                setTitle(title)
                this.summary = summary
                isIconSpaceReserved = false
                isPersistent = false
                setOnPreferenceClickListener {
                    onClick()
                    true
                }
            }

        fun switch(key: String, title: Int, summary: Int?, default: Boolean) =
            SwitchPreferenceCompat(ctx).apply {
                this.key = key
                setTitle(title)
                if (summary != null) setSummary(summary)
                setDefaultValue(default)
                isIconSpaceReserved = false
            }

        fun category(title: Int) = PreferenceCategory(ctx).apply {
            setTitle(title)
            isIconSpaceReserved = false
            screen.addPreference(this)
        }

        if (!VaultConfig.isSetUp(ctx)) {
            screen.addPreference(pref(R.string.om_vault_setup_title, getString(R.string.om_vault_setup_summary)) { setUp() })
            return
        }

        screen.addPreference(switch(VaultConfig.KEY_ENABLED, R.string.om_vault_enabled, R.string.om_vault_enabled_summary, false).apply {
            setOnPreferenceChangeListener { _, _ ->
                view?.post { rebuild() }
                true
            }
        })
        if (VaultConfig.isActive(ctx)) {
            screen.addPreference(pref(R.string.om_vault_open) { VaultEntry.openVault(hostActivity) })
        }
        val mode = VaultConfig.authMode(ctx)
        screen.addPreference(pref(R.string.om_vault_auth_mode, getString(modeTitle(mode))) { chooseMode() })
        if (mode != VaultConfig.AuthMode.BIOMETRIC) {
            screen.addPreference(pref(R.string.om_vault_change_password) { changePassword() })
        }

        val entries = category(R.string.om_vault_entries_category)
        entries.addPreference(switch(VaultConfig.Entry.HOLD_ADD.key, R.string.om_vault_entry_add, null, VaultConfig.Entry.HOLD_ADD.default))
        entries.addPreference(switch(VaultConfig.Entry.SEARCH_CODE.key, R.string.om_vault_entry_code, R.string.om_vault_entry_code_summary, VaultConfig.Entry.SEARCH_CODE.default))
        entries.addPreference(pref(
            R.string.om_vault_code_set,
            getString(if (VaultConfig.hasCode(ctx)) R.string.om_vault_code_is_set else R.string.om_vault_code_not_set)
        ) { setCode() })
        entries.addPreference(switch(VaultConfig.Entry.HOLD_HOME.key, R.string.om_vault_entry_home, null, VaultConfig.Entry.HOLD_HOME.default))
        entries.addPreference(switch(VaultConfig.Entry.HOLD_TITLE.key, R.string.om_vault_entry_title, null, VaultConfig.Entry.HOLD_TITLE.default))
        entries.addPreference(Preference(ctx).apply {
            setSummary(R.string.om_vault_entry_settings_note)
            isSelectable = false
            isIconSpaceReserved = false
            isPersistent = false
        })

        val importCategory = category(R.string.om_vault_import_category)
        importCategory.addPreference(switch(VaultConfig.KEY_SMOOTH, R.string.om_vault_smooth, R.string.om_vault_smooth_summary, true))
        importCategory.addPreference(switch(VaultConfig.KEY_COMPRESS, R.string.om_vault_compress, R.string.om_vault_compress_summary, false))
        importCategory.addPreference(switch(VaultConfig.KEY_DELETE_ORIGINALS, R.string.om_vault_delete_originals, null, false))

        screen.addPreference(pref(R.string.om_vault_delete_vault) { deleteVault() })
    }

    private fun modeTitle(mode: VaultConfig.AuthMode): Int = when (mode) {
        VaultConfig.AuthMode.PASSWORD -> R.string.om_vault_auth_password
        VaultConfig.AuthMode.BIOMETRIC -> R.string.om_vault_auth_biometric
        VaultConfig.AuthMode.BOTH -> R.string.om_vault_auth_both
    }

    private fun toast(text: CharSequence) = Toast.makeText(hostActivity, text, Toast.LENGTH_LONG).show()

    private fun pickMode(title: Int, onPicked: (VaultConfig.AuthMode) -> Unit) {
        val modes = mutableListOf(VaultConfig.AuthMode.PASSWORD)
        if (VaultBiometric.hasHardware(hostActivity)) {
            modes += VaultConfig.AuthMode.BOTH
            modes += VaultConfig.AuthMode.BIOMETRIC
        }
        MaterialAlertDialogBuilder(hostActivity)
            .setTitle(title)
            .setItems(modes.map { getString(modeTitle(it)) }.toTypedArray()) { _, which ->
                val mode = modes[which]
                val reason = if (mode != VaultConfig.AuthMode.PASSWORD) {
                    VaultBiometric.unavailableReason(hostActivity)
                } else {
                    null
                }
                if (reason != null) {
                    MaterialAlertDialogBuilder(hostActivity)
                        .setTitle(modeTitle(mode))
                        .setMessage(reason)
                        .setPositiveButton(android.R.string.ok, null)
                        .create()
                        .secure()
                        .show()
                } else if (mode == VaultConfig.AuthMode.BIOMETRIC) {
                    MaterialAlertDialogBuilder(hostActivity)
                        .setMessage(R.string.om_vault_biometric_only_warning)
                        .setPositiveButton(android.R.string.ok) { _, _ -> onPicked(mode) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .create()
                        .secure()
                        .show()
                } else {
                    onPicked(mode)
                }
            }
            .create()
            .secure()
            .show()
    }

    /** A new vault: how it unlocks, then its password (or only the fingerprint). */
    private fun setUp() {
        // The vault's files live in shared storage and outlive the app's data (reinstall, "Clear
        // data"): creating over them failed with "Vault error (4)" (already exists).
        val dir = VaultConfig.newDir(hostActivity)
        if (File(dir, ".omk").isFile) {
            foundPrevious(dir)
            return
        }
        pickMode(R.string.om_vault_auth_mode) { mode ->
            if (mode == VaultConfig.AuthMode.BIOMETRIC) {
                // No password at all: the config is sealed by a random one nobody keeps.
                create(ByteArray(32).also { SecureRandom().nextBytes(it) }, mode)
            } else {
                VaultAuth.askPassword(hostActivity, R.string.om_vault_setup_title, true) { secret ->
                    if (secret != null) create(secret, mode)
                }
            }
        }
    }

    private fun foundPrevious(dir: File) {
        val activity = hostActivity
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_vault_found_title)
            .setMessage(getString(R.string.om_vault_found_message, dir.path))
            .setPositiveButton(R.string.om_vault_found_open) { _, _ ->
                VaultConfig.rememberDir(activity, dir)
                VaultAuth.unlockWithPassword(activity) { ok ->
                    if (ok) {
                        VaultConfig.setAuthMode(activity, VaultConfig.AuthMode.PASSWORD)
                        VaultConfig.prefs(activity).edit().putBoolean(VaultConfig.KEY_ENABLED, true).apply()
                    } else {
                        VaultConfig.prefs(activity).edit().remove(VaultConfig.KEY_DIR).apply()
                    }
                    rebuild()
                }
            }
            .setNeutralButton(R.string.om_vault_found_replace) { _, _ ->
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.om_vault_delete_vault)
                    .setMessage(R.string.om_vault_delete_vault_message)
                    .setPositiveButton(R.string.om_vault_delete) { _, _ ->
                        VaultSession.lock()
                        VaultConfig.rememberDir(activity, dir)
                        VaultConfig.deleteVault(activity)
                        setUp()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                    .secure()
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .secure()
            .show()
    }

    private fun create(secret: ByteArray, mode: VaultConfig.AuthMode) {
        val activity = hostActivity
        val wait = VaultAuth.progress(activity)
        VaultAuth.background(activity, {
            VaultSession.create(activity, VaultConfig.newDir(activity), secret)
        }) { code ->
            wait.dismiss()
            if (code != OmVaultNative.Code.OK) {
                toast(VaultAuth.errorText(activity, code))
                return@background
            }
            VaultConfig.setAuthMode(activity, VaultConfig.AuthMode.PASSWORD)
            VaultConfig.prefs(activity).edit().putBoolean(VaultConfig.KEY_ENABLED, true).apply()
            if (mode == VaultConfig.AuthMode.PASSWORD) {
                rebuild()
                return@background
            }
            VaultAuth.enrollFingerprint(activity) { ok ->
                when {
                    ok -> VaultConfig.setAuthMode(activity, mode)
                    // Fingerprint only and it failed: the empty vault would never open again.
                    mode == VaultConfig.AuthMode.BIOMETRIC -> {
                        VaultSession.lock()
                        VaultConfig.deleteVault(activity)
                    }
                }
                rebuild()
            }
        }
    }

    private fun removeFingerprint() {
        VaultConfig.setBiometricBlob(hostActivity, null, null)
        VaultBiometric.deleteKey()
    }

    /** Seals the vault with a new password (or a random one for fingerprint only), then [then]. */
    private fun reseal(secret: ByteArray, then: () -> Unit) {
        val activity = hostActivity
        val wait = VaultAuth.progress(activity)
        VaultAuth.background(activity, { VaultSession.changeSecret(activity, secret) }) { code ->
            wait.dismiss()
            if (code == OmVaultNative.Code.OK) then() else toast(VaultAuth.errorText(activity, code))
        }
    }

    private fun chooseMode() {
        val activity = hostActivity
        val old = VaultConfig.authMode(activity)
        pickMode(R.string.om_vault_auth_mode) { mode ->
            if (mode == old) return@pickMode
            fun done() {
                VaultConfig.setAuthMode(activity, mode)
                rebuild()
            }
            when (mode) {
                VaultConfig.AuthMode.PASSWORD -> if (old == VaultConfig.AuthMode.BIOMETRIC) {
                    VaultAuth.askPassword(activity, R.string.om_vault_change_password, true) { secret ->
                        if (secret != null) reseal(secret) { removeFingerprint(); done() }
                    }
                } else {
                    removeFingerprint()
                    done()
                }
                VaultConfig.AuthMode.BOTH -> if (old == VaultConfig.AuthMode.BIOMETRIC) {
                    VaultAuth.askPassword(activity, R.string.om_vault_change_password, true) { secret ->
                        if (secret != null) reseal(secret) { done() }
                    }
                } else {
                    VaultAuth.enrollFingerprint(activity) { ok -> if (ok) done() }
                }
                VaultConfig.AuthMode.BIOMETRIC -> {
                    val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    if (old == VaultConfig.AuthMode.PASSWORD) {
                        VaultAuth.enrollFingerprint(activity) { ok -> if (ok) reseal(random) { done() } }
                    } else {
                        reseal(random) { done() }
                    }
                }
            }
        }
    }

    private fun changePassword() {
        VaultAuth.askPassword(hostActivity, R.string.om_vault_change_password, true) { secret ->
            if (secret != null) reseal(secret) { toast(getString(R.string.om_vault_change_password) + " ✓") }
        }
    }

    private fun setCode() {
        VaultAuth.askPassword(hostActivity, R.string.om_vault_code_set, true) { secret ->
            if (secret == null) return@askPassword
            VaultConfig.setCode(hostActivity, String(secret, Charsets.UTF_8))
            secret.fill(0)
            rebuild()
        }
    }

    private fun deleteVault() {
        MaterialAlertDialogBuilder(hostActivity)
            .setTitle(R.string.om_vault_delete_vault)
            .setMessage(R.string.om_vault_delete_vault_message)
            .setPositiveButton(R.string.om_vault_delete) { _, _ ->
                VaultSession.lock()
                VaultConfig.deleteVault(hostActivity)
                rebuild()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .secure()
            .show()
    }
}
