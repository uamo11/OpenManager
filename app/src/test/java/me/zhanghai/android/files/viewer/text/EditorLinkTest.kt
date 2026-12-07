/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Open link" of the editor's floating menu shows only for a selected URL. */
class EditorLinkTest {
    @Test
    fun selectedUrlsAreRecognized() {
        assertEquals("http://schemas.android.com/apk/res/android", linkIn("\"http://schemas.android.com/apk/res/android\""))
        assertEquals("https://github.com/uamo11/OpenManager?tab=1#x", linkIn(" https://github.com/uamo11/OpenManager?tab=1#x "))
        assertEquals("http://www.example.org", linkIn("www.example.org"))
        assertNull(linkIn("android:name"))
        assertNull(linkIn("https://a b"))
        assertNull(linkIn(""))
    }
}
