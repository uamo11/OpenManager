/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import android.content.Context
import me.zhanghai.android.files.R
import me.zhanghai.android.files.fileaction.SdCardPermissionDialogActivity
import me.zhanghai.android.files.fileaction.SdCardPermissionDialogFragment
import me.zhanghai.android.files.provider.common.UserAction
import me.zhanghai.android.files.provider.common.UserActionRequiredException
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.localizedText
import me.zhanghai.android.files.util.putArgs
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/** Android refused to change [file], in the SD card [volume], and the user can allow it. */
class SdCardPermissionRequiredException(
    file: String,
    private val volume: String
) : UserActionRequiredException(
    file, null,
    localizedText(R.string.om_sd_card_permission_needed, "OpenManager needs your permission to change files on this SD card")
) {
    override fun getUserAction(continuation: Continuation<Boolean>, context: Context): UserAction =
        UserAction(
            SdCardPermissionDialogActivity::class.createIntent().putArgs(
                SdCardPermissionDialogFragment.Args(volume) { continuation.resume(it) }
            ),
            context.getString(R.string.om_sd_card_permission_title),
            context.getString(R.string.om_sd_card_permission_needed)
        )
}
