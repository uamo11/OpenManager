/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import me.zhanghai.android.files.provider.linux.SdCardAccess.Location
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "sd card not supported? i cant delete/write anything on sd card" (1060). */
class SdCardAccessTest {

    @Test
    fun `a path in a card is the card and the path inside it`() {
        val file = SdCardAccess.locate("/storage/BB7D-EA46/App/Game/Granny's House_apks.apk")!!
        assertEquals("BB7D-EA46:App/Game/Granny's House_apks.apk", file.documentId)
        assertEquals("Granny's House_apks.apk", file.name)
        assertEquals(Location("BB7D-EA46", "App/Game"), file.parent)
        assertEquals(Location("BB7D-EA46", ""), SdCardAccess.locate("/storage/BB7D-EA46/App")!!.parent)
    }

    @Test
    fun `the card itself has no parent`() {
        for (path in listOf("/storage/BB7D-EA46", "/storage/BB7D-EA46/")) {
            val card = SdCardAccess.locate(path)!!
            assertEquals("BB7D-EA46:", card.documentId)
            assertNull(card.parent)
        }
    }

    @Test
    fun `the internal storage and the system are not cards`() {
        for (path in listOf(
            "/storage/emulated/0/Download/a.txt", "/storage/self/primary/a.txt", "/storage", "/storage/",
            "/sdcard/a.txt", "/data/local/tmp/a.txt", "/", "", "a.txt", "/storagex/BB7D-EA46/a"
        )) {
            assertNull(path, SdCardAccess.locate(path))
        }
        // Not resolved here, so never sent to the provider.
        assertNull(SdCardAccess.locate("/storage/BB7D-EA46/../emulated/0/a.txt"))
    }

    @Test
    fun `a grant covers its own folder and what is inside, nothing else`() {
        val file = Location("BB7D-EA46", "App/Game/a.apk")
        assertTrue(SdCardAccess.covers("BB7D-EA46:", file))
        assertTrue(SdCardAccess.covers("BB7D-EA46:App", file))
        assertTrue(SdCardAccess.covers("BB7D-EA46:App/Game", Location("BB7D-EA46", "App/Game")))
        assertFalse(SdCardAccess.covers("BB7D-EA46:Ap", file))
        assertFalse(SdCardAccess.covers("BB7D-EA46:App/Game/a", file))
        assertFalse(SdCardAccess.covers("1234-5678:", file))
        assertFalse(SdCardAccess.covers("primary:", file))
        assertFalse(SdCardAccess.covers("BB7D-EA46", file))
    }

    @Test
    fun `names the provider would change are refused instead`() {
        for (name in listOf("a.txt", ".nomedia", "Granny's House (1).apk", "ñandú 日本.mp4")) {
            assertTrue(name, SdCardAccess.isValidName(name))
        }
        for (name in listOf("", "a:b", "a?", "a*b", "a\\b", "a|b", "<a>", "\"a\"", "a\nb")) {
            assertFalse(name, SdCardAccess.isValidName(name))
        }
    }
}
