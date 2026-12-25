/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import me.zhanghai.android.files.R

/**
 * The editor's colors. The fixed themes are below; [APP_ID] is built at run time from the app's
 * own theme ([forApp]), so the editor looks like the rest of OpenManager in light, dark and black.
 */
class EditorTheme(
    val id: String,
    val displayName: String,
    val backgroundColor: Int,
    val gutterColor: Int,
    val gutterTextColor: Int,
    val gutterCurrentLineColor: Int,
    val gutterDividerColor: Int,
    val currentLineColor: Int,
    val textColor: Int,
    val keywordColor: Int,
    val typeColor: Int,
    val stringColor: Int,
    val numberColor: Int,
    val commentColor: Int,
    val annotationColor: Int,
    val tagColor: Int,
    val attributeColor: Int,
    val operatorColor: Int,
    /** Functions where they are made and called. */
    val functionColor: Int
) {
    /** The colors a user can set over any theme (MT Manager's editor colors). */
    enum class ColorRole(val key: String) {
        BACKGROUND("background"),
        TEXT("text"),
        GUTTER("gutter"),
        LINE_NUMBERS("line_numbers"),
        CURRENT_LINE("current_line"),
        CURSOR("cursor"),
        KEYWORD("keyword"),
        TYPE("type"),
        STRING("string"),
        NUMBER("number"),
        COMMENT("comment"),
        FUNCTION("function"),
        ANNOTATION("annotation"),
        TAG("tag"),
        ATTRIBUTE("attribute"),
        OPERATOR("operator");

        /** This role's color in [theme], opaque (the current line is shown translucent). */
        fun colorIn(theme: EditorTheme): Int = when (this) {
            BACKGROUND -> theme.backgroundColor
            TEXT -> theme.textColor
            GUTTER -> theme.gutterColor
            LINE_NUMBERS -> theme.gutterTextColor
            CURRENT_LINE -> EditorTheme.opaque(theme.currentLineColor, theme.backgroundColor)
            CURSOR -> theme.gutterCurrentLineColor
            KEYWORD -> theme.keywordColor
            TYPE -> theme.typeColor
            STRING -> theme.stringColor
            NUMBER -> theme.numberColor
            COMMENT -> theme.commentColor
            FUNCTION -> theme.functionColor
            ANNOTATION -> theme.annotationColor
            TAG -> theme.tagColor
            ATTRIBUTE -> theme.attributeColor
            OPERATOR -> theme.operatorColor
        }
    }

    /** This theme with [overrides] (by [ColorRole.key]) put over it; the same id. */
    fun withOverrides(overrides: Map<String, Int>): EditorTheme {
        if (overrides.isEmpty()) return this
        fun get(role: ColorRole, current: Int): Int =
            overrides[role.key]?.let { it or 0xFF000000.toInt() } ?: current
        return EditorTheme(
            id,
            displayName,
            backgroundColor = get(ColorRole.BACKGROUND, backgroundColor),
            gutterColor = get(ColorRole.GUTTER, gutterColor),
            gutterTextColor = get(ColorRole.LINE_NUMBERS, gutterTextColor),
            gutterCurrentLineColor = get(ColorRole.CURSOR, gutterCurrentLineColor),
            gutterDividerColor = gutterDividerColor,
            // Translucent, so the text and the selection still show through it.
            currentLineColor = overrides[ColorRole.CURRENT_LINE.key]
                ?.let { (it and 0x00FFFFFF) or 0x33000000 } ?: currentLineColor,
            textColor = get(ColorRole.TEXT, textColor),
            keywordColor = get(ColorRole.KEYWORD, keywordColor),
            typeColor = get(ColorRole.TYPE, typeColor),
            stringColor = get(ColorRole.STRING, stringColor),
            numberColor = get(ColorRole.NUMBER, numberColor),
            commentColor = get(ColorRole.COMMENT, commentColor),
            annotationColor = get(ColorRole.ANNOTATION, annotationColor),
            tagColor = get(ColorRole.TAG, tagColor),
            attributeColor = get(ColorRole.ATTRIBUTE, attributeColor),
            operatorColor = get(ColorRole.OPERATOR, operatorColor),
            functionColor = get(ColorRole.FUNCTION, functionColor)
        )
    }

    override fun equals(other: Any?): Boolean = other is EditorTheme && other.id == id
    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = id

    companion object {
        val ONE_DARK = EditorTheme(
            "one_dark",
            "One Dark Pro (MT Dark)",
            backgroundColor = 0xFF1E1E1E.toInt(),
            gutterColor = 0xFF21252B.toInt(),
            gutterTextColor = 0xFF5C6370.toInt(),
            gutterCurrentLineColor = 0xFF61AFEF.toInt(),
            gutterDividerColor = 0xFF3E4451.toInt(),
            currentLineColor = 0x1A61AFEF.toInt(),
            textColor = 0xFFDCDFE4.toInt(),
            keywordColor = 0xFFC678DD.toInt(),
            typeColor = 0xFFE5C07B.toInt(),
            stringColor = 0xFF98C379.toInt(),
            numberColor = 0xFFD19A66.toInt(),
            commentColor = 0xFF7F848E.toInt(),
            annotationColor = 0xFF61AFEF.toInt(),
            tagColor = 0xFFE06C75.toInt(),
            attributeColor = 0xFFD19A66.toInt(),
            operatorColor = 0xFF56B6C2.toInt(),
            functionColor = 0xFF61AFEF.toInt()
        )
        val DRACULA = EditorTheme(
            "dracula",
            "Dracula",
            backgroundColor = 0xFF282A36.toInt(),
            gutterColor = 0xFF21222C.toInt(),
            gutterTextColor = 0xFF6272A4.toInt(),
            gutterCurrentLineColor = 0xFFBD93F9.toInt(),
            gutterDividerColor = 0xFF44475A.toInt(),
            currentLineColor = 0x2244475A.toInt(),
            textColor = 0xFFF8F8F2.toInt(),
            keywordColor = 0xFFFF79C6.toInt(),
            typeColor = 0xFF8BE9FD.toInt(),
            stringColor = 0xFFF1FA8C.toInt(),
            numberColor = 0xFFBD93F9.toInt(),
            commentColor = 0xFF6272A4.toInt(),
            annotationColor = 0xFFFFB86C.toInt(),
            tagColor = 0xFFFF79C6.toInt(),
            attributeColor = 0xFF50FA7B.toInt(),
            operatorColor = 0xFFFF79C6.toInt(),
            functionColor = 0xFF50FA7B.toInt()
        )
        val MONOKAI = EditorTheme(
            "monokai",
            "Monokai",
            backgroundColor = 0xFF272822.toInt(),
            gutterColor = 0xFF1E1F1C.toInt(),
            gutterTextColor = 0xFF75715E.toInt(),
            gutterCurrentLineColor = 0xFFA6E22E.toInt(),
            gutterDividerColor = 0xFF3E3D32.toInt(),
            currentLineColor = 0x223E3D32.toInt(),
            textColor = 0xFFF8F8F2.toInt(),
            keywordColor = 0xFFF92672.toInt(),
            typeColor = 0xFF66D9EF.toInt(),
            stringColor = 0xFFE6DB74.toInt(),
            numberColor = 0xFFAE81FF.toInt(),
            commentColor = 0xFF75715E.toInt(),
            annotationColor = 0xFFA6E22E.toInt(),
            tagColor = 0xFFF92672.toInt(),
            attributeColor = 0xFFA6E22E.toInt(),
            operatorColor = 0xFFF92672.toInt(),
            functionColor = 0xFFA6E22E.toInt()
        )
        val GITHUB_DARK = EditorTheme(
            "github_dark",
            "GitHub Dark",
            backgroundColor = 0xFF0D1117.toInt(),
            gutterColor = 0xFF161B22.toInt(),
            gutterTextColor = 0xFF6E7681.toInt(),
            gutterCurrentLineColor = 0xFF58A6FF.toInt(),
            gutterDividerColor = 0xFF30363D.toInt(),
            currentLineColor = 0x1A58A6FF.toInt(),
            textColor = 0xFFC9D1D9.toInt(),
            keywordColor = 0xFFFF7B72.toInt(),
            typeColor = 0xFFFFA657.toInt(),
            stringColor = 0xFFA5D6FF.toInt(),
            numberColor = 0xFF79C0FF.toInt(),
            commentColor = 0xFF8B949E.toInt(),
            annotationColor = 0xFFD2A8FF.toInt(),
            tagColor = 0xFF7EE787.toInt(),
            attributeColor = 0xFF79C0FF.toInt(),
            operatorColor = 0xFFFF7B72.toInt(),
            functionColor = 0xFFD2A8FF.toInt()
        )
        val LIGHT = EditorTheme(
            "light",
            "Light / Solar",
            backgroundColor = 0xFFFBFBFB.toInt(),
            gutterColor = 0xFFF0F0F0.toInt(),
            gutterTextColor = 0xFFA0A0A0.toInt(),
            gutterCurrentLineColor = 0xFF0366D6.toInt(),
            gutterDividerColor = 0xFFE1E4E8.toInt(),
            currentLineColor = 0x150366D6.toInt(),
            textColor = 0xFF24292E.toInt(),
            keywordColor = 0xFFD73A49.toInt(),
            typeColor = 0xFF6F42C1.toInt(),
            // A blue nearly black looked like the text itself.
            stringColor = 0xFF067D17.toInt(),
            numberColor = 0xFF005CC5.toInt(),
            commentColor = 0xFF6A737D.toInt(),
            annotationColor = 0xFFE36209.toInt(),
            tagColor = 0xFF800000.toInt(),
            attributeColor = 0xFF6F42C1.toInt(),
            operatorColor = 0xFFD73A49.toInt(),
            functionColor = 0xFF0E7C86.toInt()
        )

        /** Id of the theme that takes its colors from the app's theme (the default). */
        const val APP_ID = "app"

        /** The fixed themes, in the order the picker shows them after the app's one. */
        val entries: List<EditorTheme> = listOf(ONE_DARK, DRACULA, MONOKAI, GITHUB_DARK, LIGHT)

        fun fromId(id: String): EditorTheme =
            entries.find { it.id.equals(id, ignoreCase = true) } ?: ONE_DARK

        /** What the picker lists: the app's theme first, then the fixed ones. */
        fun choices(context: Context): List<EditorTheme> = listOf(forApp(context)) + entries

        /** The theme for [id], [APP_ID] included. */
        fun fromId(context: Context, id: String): EditorTheme =
            if (id.equals(APP_ID, ignoreCase = true)) forApp(context) else fromId(id)

        /** Built from the colors of [context]'s theme (an activity's, so custom accents count). */
        fun forApp(context: Context): EditorTheme {
            val background = resolveColor(context, android.R.attr.colorBackground, WHITE)
            val bar = resolveColor(context, R.attr.colorAppBarSurface, background)
            val text = resolveColor(context, android.R.attr.textColorPrimary, BLACK)
            val secondary = resolveColor(context, android.R.attr.textColorSecondary, text)
            val primary = resolveColor(
                context, androidx.appcompat.R.attr.colorPrimary,
                resolveColor(context, androidx.appcompat.R.attr.colorAccent, 0xFF61AFEF.toInt())
            )
            return fromAppColors(
                context.getString(R.string.om_text_editor_theme_app), background, bar, text, secondary,
                primary
            )
        }

        /**
         * The app's theme as editor colors: its background and bars, its text colors and its
         * accent for keywords, the cursor and the current line. The other token colors come from
         * One Dark or Light, as the background is dark or light, made readable on it.
         */
        fun fromAppColors(
            displayName: String,
            background: Int,
            bar: Int,
            text: Int,
            secondaryText: Int,
            accent: Int
        ): EditorTheme {
            val bg = opaque(background, BLACK)
            val dark = luminance(bg) < 0.5
            val base = if (dark) ONE_DARK else LIGHT
            val textColor = readable(opaque(text, bg), bg, 4.5)
            val accentColor = readable(opaque(accent, bg), bg, 3.0)
            fun token(color: Int) = readable(color, bg, 3.0)
            return EditorTheme(
                APP_ID,
                displayName,
                backgroundColor = bg,
                gutterColor = opaque(bar, bg),
                gutterTextColor = readable(blend(opaque(secondaryText, bg), bg, 0.25f), bg, 2.0),
                gutterCurrentLineColor = accentColor,
                gutterDividerColor = blend(bg, textColor, 0.12f),
                currentLineColor = withAlpha(accentColor, if (dark) 0x1F else 0x14),
                textColor = textColor,
                // An accent as light (or dark) as the text would leave keywords in the text color.
                keywordColor = if (close(accentColor, textColor)) token(base.keywordColor) else accentColor,
                typeColor = token(base.typeColor),
                stringColor = token(base.stringColor),
                // Two blues side by side are the same to the eye.
                numberColor = token(if (close(base.numberColor, accentColor, 140)) BURNT_ORANGE else base.numberColor),
                commentColor = readable(opaque(secondaryText, bg), bg, 3.0),
                annotationColor = token(
                    // Smali instructions use it and must not look like directives (keywords).
                    if (close(base.annotationColor, accentColor)) base.operatorColor else base.annotationColor
                ),
                tagColor = token(base.tagColor),
                attributeColor = token(base.attributeColor),
                operatorColor = token(base.operatorColor),
                // The accent took the color of the keywords: theirs is free.
                functionColor = token(if (close(base.functionColor, accentColor)) base.keywordColor else base.functionColor)
            )
        }

        private fun resolveColor(context: Context, attr: Int, fallback: Int): Int {
            val array = context.obtainStyledAttributes(intArrayOf(attr))
            return try {
                array.getColorStateList(0)?.defaultColor ?: fallback
            } catch (e: Exception) {
                fallback
            } finally {
                array.recycle()
            }
        }

        // Plain arithmetic instead of Color/ColorUtils, so JVM tests can check these colors.

        private fun channel(color: Int, shift: Int): Int = (color ushr shift) and 0xFF

        private fun argb(a: Int, r: Int, g: Int, b: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

        private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

        /** [a] mixed toward [b] by [ratio] (0 = a, 1 = b), alpha included. */
        internal fun blend(a: Int, b: Int, ratio: Float): Int {
            fun mix(shift: Int) = Math.round(channel(a, shift) * (1 - ratio) + channel(b, shift) * ratio)
            return argb(mix(24), mix(16), mix(8), mix(0))
        }

        /** [color] drawn over [under], with no transparency left. */
        internal fun opaque(color: Int, under: Int): Int {
            val alpha = channel(color, 24)
            if (alpha == 0xFF) return color
            return blend(under or 0xFF000000.toInt(), color or 0xFF000000.toInt(), alpha / 255f)
        }

        /** WCAG relative luminance, 0 (black) to 1 (white). */
        internal fun luminance(color: Int): Double {
            fun linear(shift: Int): Double {
                val c = channel(color, shift) / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
        }

        /** WCAG contrast ratio of two opaque colors, 1 to 21. */
        internal fun contrast(a: Int, b: Int): Double {
            val la = luminance(a)
            val lb = luminance(b)
            return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05)
        }

        /** [color], moved toward black or white until it reaches [ratio] against [bg]. */
        private fun readable(color: Int, bg: Int, ratio: Double): Int {
            val solid = opaque(color, bg)
            if (contrast(solid, bg) >= ratio) return solid
            val toward = if (luminance(bg) < 0.5) WHITE else BLACK
            for (step in 1..9) {
                val moved = blend(solid, toward, step / 10f)
                if (contrast(moved, bg) >= ratio) return moved
            }
            return toward
        }

        private fun close(a: Int, b: Int, distance: Int = 60): Boolean =
            Math.abs(channel(a, 16) - channel(b, 16)) + Math.abs(channel(a, 8) - channel(b, 8)) +
                Math.abs(channel(a, 0) - channel(b, 0)) < distance

        private const val BURNT_ORANGE = 0xFFB5560C.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val BLACK = 0xFF000000.toInt()
    }
}