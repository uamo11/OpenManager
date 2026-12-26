/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.linux

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.appbar.MaterialToolbar
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets

/** The screen of a plugin that has one: a title and cards, one below the other. */
abstract class OmToolScreen : AppActivity() {
    protected lateinit var palette: OpenManagerPalette
    protected lateinit var content: LinearLayout
    protected lateinit var toolbar: MaterialToolbar

    protected fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    protected fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = OpenManagerPalette.from(this)
        toolbar = MaterialToolbar(this).apply {
            title = this@OmToolScreen.title
            setBackgroundColor(palette.toolbarBg)
            setTitleTextColor(palette.textPrimary)
            setNavigationIcon(R.drawable.arrow_back_icon_white_24dp)
            navigationIcon?.setTint(palette.iconTint)
            setNavigationOnClickListener { finish() }
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(24))
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            addView(content)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        toolbar.applyEdgeToEdgeInsets(applyTop = true, applyHorizontal = true)
        scroll.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = true)
    }

    protected fun text(value: CharSequence, size: Float = 13f, color: Int = palette.textSecondary) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    protected fun heading(value: CharSequence) = text(value, 13.5f, palette.accentColor).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(4), dp(16), dp(4), 0)
    }

    protected fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(palette.cardBg)
            cornerRadius = dp(14).toFloat()
            setStroke(1, palette.dividerLineColor)
        }
        for (view in views) addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** A title with a line below, and the buttons at the end. */
    protected fun entry(title: CharSequence, subtitle: CharSequence, vararg buttons: View) = card(
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 15f, palette.textPrimary))
                if (subtitle.isNotEmpty()) addView(text(subtitle, 12.5f))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for (button in buttons) {
                addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                })
            }
        }
    )

    protected fun button(label: Int, isMain: Boolean = false, onClick: () -> Unit): TextView =
        OmToolUi.pill(this, palette, getString(label), isMain, onClick)

    protected fun add(view: View) {
        content.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
    }
}
