/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.vault

import android.os.Bundle
import android.view.WindowManager
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.AppActivity
import java.io.File

/**
 * A vault screen: kept out of screenshots, screen recording and the recents preview
 * (FLAG_SECURE), and counted, so the vault locks (keys wiped) once none is in the foreground.
 */
abstract class VaultBaseActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Debug builds only: the website's screenshots (tools/web-screenshots.sh) need the list.
        if (!(BuildConfig.DEBUG && File(filesDir, "om_debug_vault_screens").exists())) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        VaultSession.screenStarted()
    }

    override fun onStop() {
        super.onStop()
        VaultSession.screenStopped(isChangingConfigurations)
    }
}
