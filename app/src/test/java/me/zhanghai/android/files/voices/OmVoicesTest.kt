/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.voices

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmVoicesTest {
    @Test
    fun readsTheListAndLeavesOutWhatIsNotAVoice() {
        val voices = OmVoices.parseCatalog(
            """{"base":"https://github.com/a/b/releases/download/c","voices":[
                {"id":"es_ES-davefx-medium","file":"x.tar.bz2","size":21,"sha256":"ab"},
                {"id":"../es_ES-a-low","file":"y.tar.bz2","size":21,"sha256":"ab"}]}"""
        )
        assertEquals(listOf("es_ES-davefx-medium"), voices.map { it.id })
        assertEquals("https://github.com/a/b/releases/download/c/x.tar.bz2", voices[0].file)
        assertEquals("Davefx · medium", voices[0].label)
        assertEquals("spa", voices[0].locale.isO3Language)
        assertEquals("ESP", voices[0].locale.isO3Country)
    }

    @Test
    fun theFolderOfAVoiceIsAlwaysInside() {
        assertTrue(OmVoice.isValidId("en_GB-southern_english_male-x_low"))
        for (id in listOf("", "..", "es_ES", "es_ES-../x-low", "es_ES-a/b-low")) assertFalse(id, OmVoice.isValidId(id))
    }

    @Test
    fun soundIsSixteenBitsAndTextIsWhatTheLibraryReads() {
        assertArrayEquals(byteArrayOf(0, 0, -1, 127, 1, -128, -1, 127), OmVoiceService.toPcm(floatArrayOf(0f, 1f, -1f, 3f)))
        assertEquals("Hola  mundo", OmVoiceService.speakable("Hola 😀\nmundo").replace("   ", "  "))
    }
}
