/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.fileaction

import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs

class SdCardPermissionDialogActivity : AppActivity() {
    private val args by args<SdCardPermissionDialogFragment.Args>()

    private lateinit var fragment: SdCardPermissionDialogFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        val tag = SdCardPermissionDialogFragment::class.java.name
        if (savedInstanceState == null) {
            fragment = SdCardPermissionDialogFragment().putArgs(args)
            supportFragmentManager.commit { add(fragment, tag) }
        } else {
            fragment = supportFragmentManager.findFragmentByTag(tag) as SdCardPermissionDialogFragment
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        if (isFinishing) {
            fragment.onFinish()
        }
    }
}
