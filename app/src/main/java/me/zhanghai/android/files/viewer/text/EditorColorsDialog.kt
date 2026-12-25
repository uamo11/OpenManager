/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.colorpicker.ColorPaletteAdapter
import me.zhanghai.android.files.colorpicker.ColorSwatchView

/**
 * MT Manager's editor colors: each color of the theme can be replaced, from a palette or by hex,
 * and put back to the theme's.
 */
object EditorColorsDialog {

    fun summary(context: Context): String {
        val count = TextEditorSettings.getColorOverrides(context).size
        return if (count == 0) {
            context.getString(R.string.om_editor_colors_from_theme)
        } else {
            context.getString(R.string.om_editor_colors_custom, count)
        }
    }

    fun show(context: Context, onChanged: () -> Unit) {
        val roles = EditorTheme.ColorRole.entries
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = roles.size
            override fun getItem(position: Int): Any = roles[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView as? RoleRow) ?: RoleRow(parent.context)
                row.bind(roles[position])
                return row
            }
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.om_editor_colors)
            .setAdapter(adapter, null)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.om_editor_colors_reset_all, null)
            .create()
        dialog.setOnShowListener {
            // Kept open: the list shows what changed.
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                TextEditorSettings.clearColorOverrides(context)
                adapter.notifyDataSetChanged()
                onChanged()
            }
            dialog.listView.setOnItemClickListener { _, _, position, _ ->
                pick(context, roles[position]) {
                    adapter.notifyDataSetChanged()
                    onChanged()
                }
            }
        }
        dialog.show()
    }

    private fun pick(context: Context, role: EditorTheme.ColorRole, onChanged: () -> Unit) {
        val current = role.colorIn(TextEditorSettings.getTheme(context))
        val colors = (listOf(current) + PALETTE.filter { it != current }).toIntArray()
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val grid = GridView(context).apply {
            adapter = ColorPaletteAdapter(colors)
            choiceMode = GridView.CHOICE_MODE_SINGLE
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(40)
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            stretchMode = GridView.STRETCH_SPACING_UNIFORM
            setSelector(android.R.color.transparent)
            setItemChecked(0, true)
        }
        val hex = EditText(context).apply {
            hint = context.getString(R.string.om_editor_color_hex_hint)
            setSingleLine()
            setText(toHex(current))
        }
        grid.setOnItemClickListener { _, _, position, _ -> hex.setText(toHex(colors[position])) }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)))
            addView(hex, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(role.titleRes()))
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.om_editor_colors_from_theme) { _, _ ->
                TextEditorSettings.setColorOverride(context, role, null)
                onChanged()
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val color = parse(hex.text.toString())
                if (color == null) {
                    Toast.makeText(context, R.string.om_editor_color_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                TextEditorSettings.setColorOverride(context, role, color)
                onChanged()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private class RoleRow(context: Context) : LinearLayout(context) {
        private val swatch = ColorSwatchView(context)
        private val name = TextView(context)
        private val value = TextView(context)

        init {
            val density = context.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(10))
            addView(swatch, LayoutParams(dp(28), dp(28)))
            val texts = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(16), 0, 0, 0)
            }
            name.textSize = 15f
            value.textSize = 13f
            value.alpha = 0.7f
            texts.addView(name)
            texts.addView(value)
            addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(role: EditorTheme.ColorRole) {
            val theme = TextEditorSettings.getTheme(context)
            val color = role.colorIn(theme)
            swatch.setColor(color)
            name.text = context.getString(role.titleRes())
            value.text = if (role.key in TextEditorSettings.getColorOverrides(context)) {
                toHex(color)
            } else {
                context.getString(R.string.om_editor_colors_from_theme)
            }
        }
    }

    private fun EditorTheme.ColorRole.titleRes(): Int = when (this) {
        EditorTheme.ColorRole.BACKGROUND -> R.string.om_editor_color_background
        EditorTheme.ColorRole.TEXT -> R.string.om_editor_color_text
        EditorTheme.ColorRole.GUTTER -> R.string.om_editor_color_gutter
        EditorTheme.ColorRole.LINE_NUMBERS -> R.string.om_editor_color_line_numbers
        EditorTheme.ColorRole.CURRENT_LINE -> R.string.om_editor_color_current_line
        EditorTheme.ColorRole.CURSOR -> R.string.om_editor_color_cursor
        EditorTheme.ColorRole.KEYWORD -> R.string.om_editor_color_keyword
        EditorTheme.ColorRole.TYPE -> R.string.om_editor_color_type
        EditorTheme.ColorRole.STRING -> R.string.om_editor_color_string
        EditorTheme.ColorRole.NUMBER -> R.string.om_editor_color_number
        EditorTheme.ColorRole.COMMENT -> R.string.om_editor_color_comment
        EditorTheme.ColorRole.FUNCTION -> R.string.om_editor_color_function
        EditorTheme.ColorRole.ANNOTATION -> R.string.om_editor_color_annotation
        EditorTheme.ColorRole.TAG -> R.string.om_editor_color_tag
        EditorTheme.ColorRole.ATTRIBUTE -> R.string.om_editor_color_attribute
        EditorTheme.ColorRole.OPERATOR -> R.string.om_editor_color_operator
    }

    internal fun toHex(color: Int): String = String.format("#%06X", color and 0xFFFFFF)

    /** "#RGB", "#RRGGBB" or "#AARRGGBB", the # optional; always opaque. */
    internal fun parse(text: String): Int? {
        var value = text.trim().removePrefix("#")
        if (value.length == 3) value = value.map { "$it$it" }.joinToString("")
        if (value.length == 8) value = value.substring(2)
        if (value.length != 6 || !value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return value.toInt(16) or 0xFF000000.toInt()
    }

    // Dark and light backgrounds, then the usual syntax colors.
    private val PALETTE = longArrayOf(
        0xFF000000, 0xFF121212, 0xFF1E1E1E, 0xFF21252B, 0xFF282A36, 0xFF272822, 0xFF2B2B2B,
        0xFF3E4451, 0xFF5C6370, 0xFF7F848E, 0xFFABB2BF, 0xFFDCDFE4, 0xFFF5F5F5, 0xFFFFFFFF,
        0xFFE06C75, 0xFFFF5370, 0xFFF44336, 0xFFD19A66, 0xFFFF9800, 0xFFE5C07B, 0xFFFFEB3B,
        0xFF98C379, 0xFF4CAF50, 0xFF50FA7B, 0xFF56B6C2, 0xFF00BCD4, 0xFF61AFEF, 0xFF2196F3,
        0xFF3F51B5, 0xFFC678DD, 0xFFBD93F9, 0xFF9C27B0, 0xFFFF79C6, 0xFFE91E63, 0xFF795548
    ).map { it.toInt() }
}
