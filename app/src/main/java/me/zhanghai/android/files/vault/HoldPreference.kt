/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder

/** Settings › Information: a normal row, unless held for 7 seconds (the vault's settings). */
class HoldPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        SecretHold.attach(holder.itemView, VaultConfig.HOLD_SETTINGS_MS, enabled = { VaultConfig.isEngineAvailable }) {
            VaultEntry.openSettings(it.context)
        }
    }
}
