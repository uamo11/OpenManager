/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import me.zhanghai.android.files.settings.SettingsUiLogic.ThemeQuickPreset
import me.zhanghai.android.files.theme.night.NightMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsUiAndPerformanceLogicTest {

    private fun resolveMainFile(relPath: String): File {
        val f1 = File("src/main/$relPath")
        return if (f1.exists()) f1 else File("app/src/main/$relPath")
    }

    private fun relativeLuminance(color: Int): Double {
        val r = ((color shr 16) and 0xFF) / 255.0
        val g = ((color shr 8) and 0xFF) / 255.0
        val b = (color and 0xFF) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    @Test
    fun testNormalizeQueryAndSynonymSearch() {
        assertEquals("", SettingsUiLogic.normalizeQuery(null))
        assertEquals("", SettingsUiLogic.normalizeQuery("   \n\t  "))
        assertEquals("diseno animacion icon", SettingsUiLogic.normalizeQuery("  Diseño   Animación   ICÓN "))

        // Matches diacritic-insensitive query across title/summary/entries
        assertTrue(
            SettingsUiLogic.matchesSearch(
                normalizedQuery = SettingsUiLogic.normalizeQuery("líneas diseño"),
                title = "Diseño de líneas máximas",
                summary = null,
                entries = null
            )
        )

        // Matches bilingual ES/EN synonyms stored in keywordsForKey
        val thumbQuery = SettingsUiLogic.normalizeQuery("miniaturas ram")
        assertTrue(
            SettingsUiLogic.matchesSearch(
                normalizedQuery = thumbQuery,
                title = "Thumbnail & icon rendering",
                summary = null,
                entries = arrayOf("Full", "Optimized", "Vector icons only"),
                keywords = SettingsUiLogic.keywordsForKey("key_thumbnail_load_mode")
            )
        )

        val amoledQuery = SettingsUiLogic.normalizeQuery("oled negro puro")
        assertTrue(
            SettingsUiLogic.matchesSearch(
                normalizedQuery = amoledQuery,
                title = "AMOLED mode",
                summary = "Save battery",
                entries = null,
                keywords = SettingsUiLogic.keywordsForKey("key_black_night_mode")
            )
        )

        // Multi-token AND semantics: all tokens must match
        assertFalse(
            SettingsUiLogic.matchesSearch(
                normalizedQuery = SettingsUiLogic.normalizeQuery("miniaturas bluetooth"),
                title = "Renderizado de miniaturas e iconos",
                summary = "Solo iconos vectoriales",
                entries = null,
                keywords = SettingsUiLogic.keywordsForKey("key_thumbnail_load_mode")
            )
        )
    }

    @Test
    fun testComputeIconBadgeColorsContrastAcrossThemes() {
        val brightYellow = 0xFFFFEB3B.toInt()
        val veryDarkNavy = 0xFF1A237E.toInt()
        val emerald = 0xFF10B981.toInt()

        // Light mode must darken overly bright semantic colors so icons remain sharp on white
        val lightYellow = SettingsUiLogic.computeIconBadgeColors(brightYellow, isDark = false, isAmoled = false)
        assertTrue(
            "Bright yellow fg must be darkened in Light mode, was lum=${relativeLuminance(lightYellow.fgColor)}",
            relativeLuminance(lightYellow.fgColor) <= 0.55
        )
        assertNotEquals(0, (lightYellow.bgColor ushr 24) and 0xFF)
        assertNotEquals(0, (lightYellow.strokeColor ushr 24) and 0xFF)

        // Dark and AMOLED must boost dark semantic colors so icons pop on dark surfaces
        val darkNavy = SettingsUiLogic.computeIconBadgeColors(veryDarkNavy, isDark = true, isAmoled = false)
        val amoledNavy = SettingsUiLogic.computeIconBadgeColors(veryDarkNavy, isDark = true, isAmoled = true)
        assertTrue(relativeLuminance(darkNavy.fgColor) > relativeLuminance(veryDarkNavy))
        assertEquals(darkNavy.fgColor, amoledNavy.fgColor)

        val darkEmerald = SettingsUiLogic.computeIconBadgeColors(emerald, isDark = true, isAmoled = false)
        val lightEmerald = SettingsUiLogic.computeIconBadgeColors(emerald, isDark = false, isAmoled = false)
        assertNotEquals(darkEmerald.bgColor, lightEmerald.bgColor)
    }

    @Test
    fun testResolveThemeQuickPresetAllCombinations() {
        assertEquals(ThemeQuickPreset.LIGHT, SettingsUiLogic.resolveThemeQuickPreset(NightMode.OFF, false))
        assertEquals(ThemeQuickPreset.LIGHT, SettingsUiLogic.resolveThemeQuickPreset(NightMode.OFF, true))
        assertEquals(ThemeQuickPreset.DARK, SettingsUiLogic.resolveThemeQuickPreset(NightMode.ON, false))
        assertEquals(ThemeQuickPreset.AMOLED, SettingsUiLogic.resolveThemeQuickPreset(NightMode.ON, true))
        assertEquals(ThemeQuickPreset.SYSTEM, SettingsUiLogic.resolveThemeQuickPreset(NightMode.FOLLOW_SYSTEM, false))
        assertEquals(ThemeQuickPreset.SYSTEM, SettingsUiLogic.resolveThemeQuickPreset(NightMode.AUTO_TIME, true))
    }

    @Test
    fun testComputeVisibleRefreshRangeEdgeCasesAndClamping() {
        assertNull(SettingsUiLogic.computeVisibleRefreshRange(0, 5, 0))
        assertNull(SettingsUiLogic.computeVisibleRefreshRange(-1, 5, 20))
        assertNull(SettingsUiLogic.computeVisibleRefreshRange(6, 2, 20))

        // Standard viewport with buffer = 4 clamped cleanly at bounds
        assertEquals(0..11, SettingsUiLogic.computeVisibleRefreshRange(2, 7, 50, buffer = 4))
        assertEquals(41..49, SettingsUiLogic.computeVisibleRefreshRange(45, 48, 50, buffer = 4))
        assertEquals(0..0, SettingsUiLogic.computeVisibleRefreshRange(0, 0, 1, buffer = 4))
    }

    @Test
    fun testSettingsXmlIncludesHubPerformanceCategoryAndIconMenus() {
        val settingsFile = resolveMainFile("res/xml/settings.xml")
        assertTrue("settings.xml must exist", settingsFile.exists())
        val xml = settingsFile.readText()

        assertTrue(xml.contains("android:key=\"key_appearance_performance_hub\""))
        assertTrue(xml.contains("me.zhanghai.android.files.settings.AppearancePerformanceHubPreference"))
        assertTrue(xml.contains("android:key=\"key_category_visual_performance\""))
        assertTrue(xml.contains("me.zhanghai.android.files.settings.IconMenuPreference"))
        assertFalse(
            "SimpleMenuPreference should be replaced by IconMenuPreference in settings.xml",
            xml.contains("rikka.preference.SimpleMenuPreference")
        )
        assertTrue(
            "Auto update toggle must remain SwitchPreferenceCompat",
            xml.contains("<SwitchPreferenceCompat") && xml.contains("@string/pref_key_auto_check_updates")
        )
    }

    @Test
    fun testShizukuAndTerminalNotificationVectorsAreCleanMonochrome() {
        val shizukuSvg = resolveMainFile("res/drawable/ic_shizuku.xml").readText()
        assertTrue(shizukuSvg.contains("<vector"))
        assertTrue(shizukuSvg.contains("#FFFFFFFF"))
        assertFalse("Old teardrop color #00B0FF must not remain in ic_shizuku.xml", shizukuSvg.contains("#00B0FF"))

        val termNotifSvg = resolveMainFile("res/drawable/ic_terminal_notification_24dp.xml").readText()
        assertTrue(termNotifSvg.contains("<vector"))
        assertTrue(termNotifSvg.contains("#FFFFFFFF"))
        assertFalse("Terminal notification icon must stay transparent stroke, not solid fill", termNotifSvg.contains("#2855A6"))

        val iconHelper = resolveMainFile("java/me/zhanghai/android/files/settings/SettingsIconHelper.kt").readText()
        assertFalse(iconHelper.contains("\"key_request_shell_permission\" -> IconSpec(R.drawable.ic_shizuku, COLOR_BLUE, preserveOriginalColors = true)"))
        assertFalse(iconHelper.contains("\"key_install_shizuku\" -> IconSpec(R.drawable.ic_shizuku, COLOR_INDIGO, preserveOriginalColors = true)"))
        assertFalse(iconHelper.contains("\"key_use_shizuku_install\" -> IconSpec(R.drawable.ic_shizuku, COLOR_CYAN, preserveOriginalColors = true)"))

        val notifTemplate = resolveMainFile("java/me/zhanghai/android/files/terminal/ScriptExecutionNotificationTemplate.kt").readText()
        assertTrue(notifTemplate.contains("smallIcon = R.drawable.ic_terminal_notification_24dp"))

        val execService = resolveMainFile("java/me/zhanghai/android/files/terminal/ScriptExecutionService.kt").readText()
        assertTrue(execService.contains("addAction(R.drawable.ic_terminal_notification_24dp"))
    }

    @Test
    fun testMemoryAndLeakHardeningWired() {
        val coilInit = resolveMainFile("java/me/zhanghai/android/files/coil/CoilInitializer.kt").readText()
        assertTrue(coilInit.contains("maxSizePercent(0.15)"))
        assertTrue(coilInit.contains("allowRgb565(true)"))
        assertTrue(coilInit.contains("memoryCache?.trimMemory"))

        val iconLoader = resolveMainFile("java/me/zhanghai/android/files/appmanager/NativeAppIconLoader.kt").readText()
        assertTrue(iconLoader.contains("fun trim("))

        val initializers = resolveMainFile("java/me/zhanghai/android/files/app/AppInitializers.kt").readText()
        assertTrue(initializers.contains("trimCoilMemory(level)"))
        assertTrue(initializers.contains("NativeAppIconLoader.trim"))
        assertTrue(initializers.contains("SettingsIconHelper.clearCaches()"))
        assertTrue(initializers.contains("InstalledAppsActivity.clearCache()"))

        val fragment = resolveMainFile("java/me/zhanghai/android/files/filelist/FileListFragment.kt").readText()
        assertTrue(fragment.contains("ShizukuManager.removeBinderListener(shizukuBinderListener)"))

        val activity = resolveMainFile("java/me/zhanghai/android/files/filelist/FileListActivity.kt").readText()
        assertTrue(activity.contains("lastAppliedPalette == palette"))
        assertTrue(activity.contains("lastNavIconIsSelection"))
    }

    @Test
    fun testLightModeDrawerAndFolderIconsUseThemeResources() {
        val dirIcon = resolveMainFile("res/drawable/file_directory_icon.xml").readText()
        assertTrue(dirIcon.contains("@color/file_directory_badge_bg"))
        assertTrue(dirIcon.contains("@color/file_directory_folder_fill"))
        assertFalse(dirIcon.contains("#151515"))

        val parentDirIcon = resolveMainFile("res/drawable/file_parent_directory_icon.xml").readText()
        assertTrue(parentDirIcon.contains("@color/file_parent_directory_badge_bg"))
        assertTrue(parentDirIcon.contains("@color/file_parent_directory_folder_fill"))
        assertTrue(parentDirIcon.contains("@color/file_parent_directory_arrow_fill"))

        val lightColors = resolveMainFile("res/values/colors.xml").readText()
        val nightColors = resolveMainFile("res/values-night/colors.xml").readText()
        assertTrue(lightColors.contains("<color name=\"file_directory_badge_bg\">#DFE6EE</color>"))
        assertTrue(nightColors.contains("<color name=\"file_directory_badge_bg\">#151515</color>"))

        val layout = resolveMainFile("res/layout/file_list_activity.xml").readText()
        val appsBlock = layout.substringAfter("drawerItemInstalledApps").substringBefore("drawerItemRunningApps")
        val runningBlock = layout.substringAfter("drawerItemRunningApps").substringBefore("drawerItemTextEditor")
        assertTrue(appsBlock.contains("ic_apps_white_24dp") && appsBlock.contains("app:tint=\"#DCDCDC\""))
        assertTrue(runningBlock.contains("ic_running_apps_white_24dp") && runningBlock.contains("app:tint=\"#DCDCDC\""))
    }

    @Test
    fun themeFollowsTheSystemUntilTheUserPicksOne() {
        // Owner report (Android 11): a phone in light mode got OpenManager dark; MT Manager was light.
        val prefs = resolveMainFile("res/values/donottranslate_prefs.xml").readText()
        val default = Regex("""name="pref_default_value_night_mode">(\d+)<""").find(prefs)!!.groupValues[1].toInt()
        assertEquals(NightMode.FOLLOW_SYSTEM, NightMode.values()[default])
    }

    @Test
    fun appIconsAreDrawnWithoutThePhotoFrame() {
        // The dark frame behind list thumbnails showed as a black/white border around APK icons.
        val adapter = resolveMainFile("java/me/zhanghai/android/files/filelist/FileListAdapter.kt").readText()
        assertTrue(adapter.contains("val framed = !file.mimeType.isApk"))
        assertTrue(adapter.contains("background = if (framed) holder.thumbnailFrameDrawable else null"))
    }

    @Test
    fun apktoolBuildsGetTheLargeHeapAndStopOnOutOfMemory() {
        // User crash log (Redmi Note 9 Pro, 2.0.61): the 256 MB heap filled while building an APK.
        val manifest = resolveMainFile("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:largeHeap=\"true\""))
        val engine = resolveMainFile("java/me/zhanghai/android/files/filelist/ApktoolEngine.kt").readText()
        // Smali hands it over wrapped (RuntimeException(ExecutionException(OutOfMemoryError))).
        assertTrue(engine.contains("while (cause != null && cause !is OutOfMemoryError) cause = cause.cause"))
        assertTrue(engine.contains("Not enough memory to assemble"))
    }
}
