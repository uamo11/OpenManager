/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * The look of folder and file icons (Settings > Appearance), owner request for 3.0.0:
 * Classic (MT-like badges, the default), 3D (glossy tiles, 3D folders) and Paper (sheets with a
 * colored label). The 3D and Paper drawables are made by tools/icons/gen_icon_styles.py. Each
 * style also gives the ".." row and the toolbar's back arrow their own color.
 */
object FileIconStyles {

    const val CLASSIC = 0
    const val THREE_D = 1
    const val PAPER = 2
    const val DESKTOP = 3

    /** Classic icon, its 3D, Paper and Desktop (3.0.4) version. */
    private val TABLE: Array<IntArray> = arrayOf(
        intArrayOf(R.drawable.file_apk_icon, R.drawable.file3d_apk_icon, R.drawable.filepaper_apk_icon, R.drawable.filedesk_apk_icon),
        intArrayOf(R.drawable.file_archive_icon, R.drawable.file3d_archive_icon, R.drawable.filepaper_archive_icon, R.drawable.filedesk_archive_icon),
        intArrayOf(R.drawable.file_arsc_icon, R.drawable.file3d_arsc_icon, R.drawable.filepaper_arsc_icon, R.drawable.filedesk_arsc_icon),
        intArrayOf(R.drawable.file_audio_icon, R.drawable.file3d_audio_icon, R.drawable.filepaper_audio_icon, R.drawable.filedesk_audio_icon),
        intArrayOf(R.drawable.file_calendar_icon, R.drawable.file3d_calendar_icon, R.drawable.filepaper_calendar_icon, R.drawable.filedesk_calendar_icon),
        intArrayOf(R.drawable.file_certificate_icon, R.drawable.file3d_certificate_icon, R.drawable.filepaper_certificate_icon, R.drawable.filedesk_certificate_icon),
        intArrayOf(R.drawable.file_code_icon, R.drawable.file3d_code_icon, R.drawable.filepaper_code_icon, R.drawable.filedesk_code_icon),
        intArrayOf(R.drawable.file_contact_icon, R.drawable.file3d_contact_icon, R.drawable.filepaper_contact_icon, R.drawable.filedesk_contact_icon),
        intArrayOf(R.drawable.file_dex_icon, R.drawable.file3d_dex_icon, R.drawable.filepaper_dex_icon, R.drawable.filedesk_dex_icon),
        intArrayOf(R.drawable.file_directory_icon, R.drawable.file3d_directory_icon, R.drawable.filepaper_directory_icon, R.drawable.filedesk_directory_icon),
        intArrayOf(R.drawable.file_document_icon, R.drawable.file3d_document_icon, R.drawable.filepaper_document_icon, R.drawable.filedesk_document_icon),
        intArrayOf(R.drawable.file_ebook_icon, R.drawable.file3d_ebook_icon, R.drawable.filepaper_ebook_icon, R.drawable.filedesk_ebook_icon),
        intArrayOf(R.drawable.file_email_icon, R.drawable.file3d_email_icon, R.drawable.filepaper_email_icon, R.drawable.filedesk_email_icon),
        intArrayOf(R.drawable.file_excel_icon, R.drawable.file3d_excel_icon, R.drawable.filepaper_excel_icon, R.drawable.filedesk_excel_icon),
        intArrayOf(R.drawable.file_font_icon, R.drawable.file3d_font_icon, R.drawable.filepaper_font_icon, R.drawable.filedesk_font_icon),
        intArrayOf(R.drawable.file_generic_icon, R.drawable.file3d_generic_icon, R.drawable.filepaper_generic_icon, R.drawable.filedesk_generic_icon),
        intArrayOf(R.drawable.file_image_icon, R.drawable.file3d_image_icon, R.drawable.filepaper_image_icon, R.drawable.filedesk_image_icon),
        intArrayOf(R.drawable.file_parent_directory_icon, R.drawable.file3d_parent_directory_icon, R.drawable.filepaper_parent_directory_icon, R.drawable.filedesk_parent_directory_icon),
        intArrayOf(R.drawable.file_pdf_icon, R.drawable.file3d_pdf_icon, R.drawable.filepaper_pdf_icon, R.drawable.filedesk_pdf_icon),
        intArrayOf(R.drawable.file_powerpoint_icon, R.drawable.file3d_powerpoint_icon, R.drawable.filepaper_powerpoint_icon, R.drawable.filedesk_powerpoint_icon),
        intArrayOf(R.drawable.file_presentation_icon, R.drawable.file3d_presentation_icon, R.drawable.filepaper_presentation_icon, R.drawable.filedesk_presentation_icon),
        intArrayOf(R.drawable.file_sh_icon, R.drawable.file3d_sh_icon, R.drawable.filepaper_sh_icon, R.drawable.filedesk_sh_icon),
        intArrayOf(R.drawable.file_so_icon, R.drawable.file3d_so_icon, R.drawable.filepaper_so_icon, R.drawable.filedesk_so_icon),
        intArrayOf(R.drawable.file_spreadsheet_icon, R.drawable.file3d_spreadsheet_icon, R.drawable.filepaper_spreadsheet_icon, R.drawable.filedesk_spreadsheet_icon),
        intArrayOf(R.drawable.file_text_icon, R.drawable.file3d_text_icon, R.drawable.filepaper_text_icon, R.drawable.filedesk_text_icon),
        intArrayOf(R.drawable.file_video_icon, R.drawable.file3d_video_icon, R.drawable.filepaper_video_icon, R.drawable.filedesk_video_icon),
        intArrayOf(R.drawable.file_word_icon, R.drawable.file3d_word_icon, R.drawable.filepaper_word_icon, R.drawable.filedesk_word_icon),
        intArrayOf(R.drawable.file_xml_mt_icon, R.drawable.file3d_xml_mt_icon, R.drawable.filepaper_xml_mt_icon, R.drawable.filedesk_xml_mt_icon),
        intArrayOf(R.drawable.ic_exec_elf_generic, R.drawable.file3d_elf_icon, R.drawable.filepaper_elf_icon, R.drawable.filedesk_elf_icon),
        intArrayOf(R.drawable.file_directory_thumbnail, R.drawable.file3d_directory_icon, R.drawable.filepaper_directory_icon, R.drawable.filedesk_directory_icon),
    )

    private val BY_CLASSIC: Map<Int, IntArray> = HashMap<Int, IntArray>(TABLE.size * 2).apply {
        for (row in TABLE) put(row[0], row)
    }

    @Volatile
    private var cached = -1

    /** The chosen style; read once from the settings, then kept by [update]. */
    val current: Int
        get() {
            val value = cached
            if (value >= 0) return value
            return parse(Settings.FILE_ICON_STYLE.valueCompat).also { cached = it }
        }

    fun parse(value: String?): Int = value?.toIntOrNull()?.takeIf { it in CLASSIC..DESKTOP } ?: CLASSIC

    /** Keeps the new choice; true when it changed (the lists then redraw their icons). */
    fun update(value: String?): Boolean {
        val style = parse(value)
        if (style == cached) return false
        cached = style
        return true
    }

    /** [classic] as drawn in [style]; a drawable the styles do not cover stays as it is. */
    @DrawableRes
    fun styled(@DrawableRes classic: Int, style: Int = current): Int {
        if (style == CLASSIC) return classic
        val row = BY_CLASSIC[classic] ?: return classic
        return row[style]
    }

    /** Every classic icon the styles redraw (tests). */
    val classicIcons: List<Int> get() = TABLE.map { it[0] }
}
