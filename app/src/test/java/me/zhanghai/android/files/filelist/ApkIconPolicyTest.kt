/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** APK icons tell one APK from another: they show even in "vector icons only" (Valknut_77 report). */
class ApkIconPolicyTest {

    @Test
    fun apkIconsShowInEveryModeExceptWhileFlingingInVectorMode() {
        for (mode in 0..2) assertTrue("mode $mode", FileListEngine.canDecodeApkIcons(mode, flinging = false))
        assertFalse(FileListEngine.canDecodeApkIcons(2, flinging = true))
        // Photos and videos still follow the mode: none in vector mode.
        assertFalse(FileListEngine.canDecodeThumbnails(2, ultraRam = true, flinging = false, itemCount = 10))
    }
}
