/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Gboard's spacebar swipe (move the cursor) and backspace swipe (delete words) need the text around
 * the cursor and setSelection. sora's disallowSuggestions switches both off, so suggestions are
 * turned off through the input type instead (user report: the swipes did nothing in the editor).
 * Which type: see [CodeKeyboard] (user report: Gboard turned "print" into "primer").
 */
class TextEditorKeyboardTest {

    private val fragment = (File("src/main").takeIf { it.isDirectory } ?: File("app/src/main"))
        .resolve("java/me/zhanghai/android/files/viewer/text/TextEditorFragment.kt").readText()

    @Test
    fun keyboardGesturesAreNotDisabled() {
        assertFalse(fragment.contains("disallowSuggestions = true"))
        assertTrue(fragment.contains("disallowSuggestions = false"))
    }

    @Test
    fun keyboardsLeaveCodeAsItIsTyped() {
        val exact = CodeKeyboard.inputType(correction = false, composedLanguage = false)
        // What Android itself takes for a visible password: the class and the variation, exactly.
        assertEquals(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            exact and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        )
        assertTrue(exact and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertEquals(0, exact and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertTrue(fragment.contains("CodeKeyboard.inputType(ctx) or InputType.TYPE_TEXT_FLAG_MULTI_LINE"))
    }

    @Test
    fun composedLanguagesAndTheSettingKeepTheKeyboardsWords() {
        val composed = CodeKeyboard.inputType(correction = false, composedLanguage = true)
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, composed)
        for (composedLanguage in listOf(false, true)) {
            assertEquals(InputType.TYPE_CLASS_TEXT, CodeKeyboard.inputType(true, composedLanguage))
        }
        for (tag in listOf("zh", "zh_CN", "zh-Hans-CN", "ja_JP", "ko", "vi-VN", "yue-Hant-HK")) {
            assertTrue(tag, CodeKeyboard.isComposedLanguage(tag))
        }
        for (tag in listOf("", "es", "es_US", "en-US", "ru", "pt_BR", "in", "zu")) {
            assertFalse(tag, CodeKeyboard.isComposedLanguage(tag))
        }
    }
}
