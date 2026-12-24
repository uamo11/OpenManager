/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.content.getSystemService
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * What the code fields ask of the on-screen keyboard: to type what is typed (3.8.5).
 *
 * TYPE_TEXT_FLAG_NO_SUGGESTIONS is the standard way to ask for it, but Gboard still corrects
 * ("print" became "primer", user report). A text of the "visible password" kind, as the terminal
 * uses, is the one keyboards leave alone. Unlike sora's disallowSuggestions it hides nothing from
 * the keyboard, so Gboard's spacebar and backspace swipes keep the text they need.
 */
object CodeKeyboard {
    private const val EXACT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

    /** Their words are chosen from what the keyboard proposes, which that kind of field turns off. */
    private val COMPOSED_LANGUAGES = setOf("zh", "ja", "ko", "vi", "yue", "cmn")

    fun inputType(context: Context): Int = inputType(
        TextEditorSettings.isKeyboardCorrection(context), isComposedLanguageInUse(context)
    )

    fun inputType(correction: Boolean, composedLanguage: Boolean): Int = when {
        correction -> InputType.TYPE_CLASS_TEXT
        composedLanguage -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        else -> EXACT
    }

    fun isComposedLanguage(tag: String): Boolean =
        tag.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT) in COMPOSED_LANGUAGES

    /** One of the languages of the phone or of its current keyboard is a composed one. */
    private fun isComposedLanguageInUse(context: Context): Boolean {
        val locales = LocaleListCompat.getAdjustedDefault()
        for (i in 0 until locales.size()) {
            if (isComposedLanguage(locales[i]!!.language)) return true
        }
        return runCatching {
            context.getSystemService<InputMethodManager>()!!
                .getEnabledInputMethodSubtypeList(null, true).any {
                    @Suppress("DEPRECATION")
                    isComposedLanguage(it.locale) ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isComposedLanguage(it.languageTag))
                }
        }.getOrDefault(false)
    }

    /** For the plain fields that take code: [inputType] keeping their lines and their font. */
    fun applyTo(edit: EditText) {
        val multiLine = edit.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE
        val wanted = inputType(edit.context) or multiLine
        if (edit.inputType == wanted) return
        val font = edit.typeface
        edit.inputType = wanted
        edit.typeface = font
        // It is no password: password managers must not offer to fill or save it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            edit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
    }
}
