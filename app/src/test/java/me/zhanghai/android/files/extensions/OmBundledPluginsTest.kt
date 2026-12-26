/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** 3.8.21: Python Runner and Text Translator come inside the app. */
class OmBundledPluginsTest {
    private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }

    @Test
    fun thePackagesInsideTheAppAreTheOnesItDeclares() {
        for (bundled in OmBundledPlugins.ALL) {
            val manifest = OmPackageSecurity.readPackage(File(assets, bundled.asset).readBytes(), bundled.sha256).plugin!!
            assertEquals(bundled.id, manifest.id)
            assertEquals(bundled.version, manifest.version)
            assertTrue(manifest.isConfigurable)
            assertEquals(setOf("es", "zh-CN", "ru", "pt-BR", "id", "vi"), manifest.translations.keys)
        }
    }

    @Test
    fun onlyMissingOrOlderOnesAreInstalled() {
        val (python, translator) = OmBundledPlugins.ALL
        fun ids(vararg installed: Pair<String, String>) = OmBundledPlugins.outdated(mapOf(*installed)).map { it.id }
        assertEquals(listOf(python.id, translator.id), ids())
        assertEquals(listOf(python.id), ids(python.id to "1.4.0", translator.id to translator.version))
        assertEquals(emptyList<String>(), ids(python.id to python.version, translator.id to "9.0.0"))
    }

    @Test
    fun anUpdateKeepsBeingOffAndTheSettings() {
        val dir = File(System.getProperty("java.io.tmpdir"), "om-bundled-${System.nanoTime()}").apply { mkdirs() }
        OmExtensionStorage.resetCacheForTests()
        try {
            val bundled = OmBundledPlugins.ALL.first { it.id == OmBundledPlugins.PYTHON }
            val bytes = File(assets, bundled.asset).readBytes()
            OmPluginManager.installFromBytes(dir, bytes, bundled.sha256).getOrThrow()
            assertEquals(1, OmPluginManager.fileActionsFor("py").size)
            OmExtensionStorage.updateIndex(dir) { index ->
                index.copy(plugins = index.plugins.map {
                    it.copy(enabled = false, settingsValues = mapOf("engine" to "embedded"))
                })
            }
            OmPluginManager.installFromBytes(dir, bytes, bundled.sha256).getOrThrow()
            val record = OmPluginManager.installedPlugins().single()
            assertFalse(record.enabled)
            assertEquals("embedded", OmPluginManager.settingsFor(bundled.id)["engine"])
            assertTrue(OmPluginManager.fileActionsFor("py").isEmpty())
        } finally {
            dir.deleteRecursively()
            OmExtensionStorage.resetCacheForTests()
            OmPluginManager.rebuildFrom(OmExtensionStorage.ExtensionIndex())
        }
    }

    @Test
    fun itTranslatesToTheLanguageOfTheAppUntilAnotherIsPicked() {
        val languages = OmTranslateLanguages
        assertEquals("ru", languages.resolve(null, "en", "ru-RU"))
        assertEquals("pt", languages.resolve(null, "en", "pt-BR"))
        assertEquals("ja", languages.resolve("ja", "en", "ru-RU"))
        // Not offered: the plugin's own.
        assertEquals("en", languages.resolve(null, "en", "it-IT"))
        assertEquals("zh-CN", languages.tagOf(Locale.forLanguageTag("zh-Hans-CN")))
        assertEquals("id-ID", languages.tagOf(Locale("in", "ID")))
    }
}
