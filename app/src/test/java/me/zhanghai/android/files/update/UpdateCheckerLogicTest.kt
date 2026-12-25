/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection

class UpdateCheckerLogicTest {

    @Test
    fun testVersionComparison() {
        // Newer versions
        assertTrue(UpdateChecker.isVersionNewer("1.9.51", "1.9.50"))
        assertTrue(UpdateChecker.isVersionNewer("v1.9.51", "1.9.50"))
        assertTrue(UpdateChecker.isVersionNewer("1.10.0", "1.9.50"))
        assertTrue(UpdateChecker.isVersionNewer("3.8.10", "3.8.9"))
        assertFalse(UpdateChecker.isVersionNewer("3.8.9", "3.8.10"))
        assertTrue(UpdateChecker.isVersionNewer("2.0.0", "1.9.50"))
        assertTrue(UpdateChecker.isVersionNewer("1.9.50.1", "1.9.50"))

        // Equal or older versions
        assertFalse(UpdateChecker.isVersionNewer("1.9.50", "1.9.50"))
        assertFalse(UpdateChecker.isVersionNewer("v1.9.50", "1.9.50"))
        assertFalse(UpdateChecker.isVersionNewer("1.9.49", "1.9.50"))
        assertFalse(UpdateChecker.isVersionNewer("1.8.99", "1.9.50"))
        assertFalse(UpdateChecker.isVersionNewer("1.9.50", "1.9.50.1"))
    }

    @Test
    fun testSelectAssetForDebugAndReleaseChannels() {
        val assets = listOf(
            ReleaseAsset("OpenManager-v1.9.51-release.apk", 36622438L, "https://github.com/uamo11/OpenManager/releases/download/v1.9.51/OpenManager-v1.9.51-release.apk"),
            ReleaseAsset("OpenManager-v1.9.51-debug.apk", 36879410L, "https://github.com/uamo11/OpenManager/releases/download/v1.9.51/OpenManager-v1.9.51-debug.apk")
        )

        // Debug build must pick debug APK
        val debugAsset = UpdateChecker.selectAssetForDevice(assets, isDebug = true)
        assertNotNull(debugAsset)
        assertEquals("OpenManager-v1.9.51-debug.apk", debugAsset!!.name)

        // Release build must pick release APK
        val releaseAsset = UpdateChecker.selectAssetForDevice(assets, isDebug = false)
        assertNotNull(releaseAsset)
        assertEquals("OpenManager-v1.9.51-release.apk", releaseAsset!!.name)
    }

    @Test
    fun testSelectAssetFallbackWhenOnlySingleApkPresent() {
        val assets = listOf(
            ReleaseAsset("OpenManager-v1.9.51-universal.apk", 35000000L, "https://github.com/uamo11/OpenManager/releases/download/v1.9.51/OpenManager-v1.9.51-universal.apk")
        )

        val debugAsset = UpdateChecker.selectAssetForDevice(assets, isDebug = true)
        assertNotNull(debugAsset)
        assertEquals("OpenManager-v1.9.51-universal.apk", debugAsset!!.name)

        val releaseAsset = UpdateChecker.selectAssetForDevice(assets, isDebug = false)
        assertNotNull(releaseAsset)
        assertEquals("OpenManager-v1.9.51-universal.apk", releaseAsset!!.name)
    }

    @Test
    fun testSelectAssetEmptyReturnsNull() {
        assertNull(UpdateChecker.selectAssetForDevice(emptyList(), isDebug = false))
    }

    @Test
    fun testParseReleaseJson() {
        val mockJson = """
            {
              "tag_name": "v1.9.51",
              "name": "OpenManager v1.9.51: Update System",
              "html_url": "https://github.com/uamo11/OpenManager/releases/tag/v1.9.51",
              "body": "- Added in-app updater\n- Added auto-check switch",
              "assets": [
                {
                  "name": "OpenManager-v1.9.51-debug.apk",
                  "size": 36879410,
                  "browser_download_url": "https://github.com/uamo11/OpenManager/releases/download/v1.9.51/OpenManager-v1.9.51-debug.apk"
                },
                {
                  "name": "OpenManager-v1.9.51-release.apk",
                  "size": 36622438,
                  "browser_download_url": "https://github.com/uamo11/OpenManager/releases/download/v1.9.51/OpenManager-v1.9.51-release.apk"
                }
              ]
            }
        """.trimIndent()

        // Test Release parsing
        val releaseInfo = UpdateChecker.parseReleaseJson(mockJson, isDebug = false)
        assertNotNull(releaseInfo)
        assertEquals("v1.9.51", releaseInfo!!.tagName)
        assertEquals("1.9.51", releaseInfo.version)
        assertEquals("OpenManager-v1.9.51-release.apk", releaseInfo.targetAsset.name)
        assertEquals(36622438L, releaseInfo.targetAsset.size)
        assertFalse(releaseInfo.isDebugChannel)

        // Test Debug parsing
        val debugInfo = UpdateChecker.parseReleaseJson(mockJson, isDebug = true)
        assertNotNull(debugInfo)
        assertEquals("OpenManager-v1.9.51-debug.apk", debugInfo!!.targetAsset.name)
        assertEquals(36879410L, debugInfo.targetAsset.size)
        assertTrue(debugInfo.isDebugChannel)
    }

    @Test
    fun testParseReleaseListJsonSelectsHighestVersion() {
        val mockListJson = """
            [
              {
                "tag_name": "v1.9.59",
                "name": "OpenManager v1.9.59",
                "body": "Fixed insets and latency",
                "assets": [
                  { "name": "OpenManager-v1.9.59-release.apk", "size": 30000000, "browser_download_url": "https://example.com/v1.9.59.apk" }
                ]
              },
              {
                "tag_name": "v1.9.65",
                "name": "OpenManager v1.9.65",
                "body": "Added DOCX reader",
                "assets": [
                  { "name": "OpenManager-v1.9.65-release.apk", "size": 31000000, "browser_download_url": "https://example.com/v1.9.65.apk" }
                ]
              },
              {
                "tag_name": "v1.9.60",
                "name": "OpenManager v1.9.60",
                "body": "Fixed update dialog buttons",
                "assets": [
                  { "name": "OpenManager-v1.9.60-release.apk", "size": 30500000, "browser_download_url": "https://example.com/v1.9.60.apk" }
                ]
              }
            ]
        """.trimIndent()

        val parsed = UpdateChecker.parseReleaseListJson(mockListJson, isDebug = false, currentVersion = "1.9.55")
        assertNotNull(parsed)
        // Must choose 1.9.65 as highest version regardless of order in list!
        assertEquals("1.9.65", parsed!!.version)
        assertEquals("v1.9.65", parsed.tagName)
        assertEquals("OpenManager-v1.9.65-release.apk", parsed.targetAsset.name)

        // Must show ONLY the notes of the latest release (1.9.65), never old releases!
        assertTrue(parsed.body.contains("Added DOCX reader"))
        assertFalse(parsed.body.contains("Fixed update dialog buttons"))
        assertFalse(parsed.body.contains("Fixed insets and latency"))
    }

    @Test
    fun testParseReleaseAtomFeed() {
        val mockAtom = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1438677536/v1.9.65</id>
                <title>OpenManager v1.9.65: DOCX Reader</title>
                <link rel="alternate" type="text/html" href="https://github.com/uamo11/OpenManager/releases/tag/v1.9.65"/>
                <content type="html">&lt;h1&gt;Word Reader&lt;/h1&gt;&lt;p&gt;Added DOCX support&lt;/p&gt;</content>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1438677536/v1.9.64</id>
                <title>OpenManager v1.9.64: PDF Reader</title>
                <link rel="alternate" type="text/html" href="https://github.com/uamo11/OpenManager/releases/tag/v1.9.64"/>
                <content type="html">&lt;h1&gt;PDF Reader&lt;/h1&gt;&lt;p&gt;Added PDF viewer&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()

        val parsed = UpdateChecker.parseReleaseAtomFeed(mockAtom, isDebug = false, currentVersion = "1.9.60")
        assertNotNull(parsed)
        assertEquals("1.9.65", parsed!!.version)
        assertEquals("v1.9.65", parsed.tagName)
        assertEquals("OpenManager-v1.9.65-release.apk", parsed.targetAsset.name)
        assertTrue(parsed.targetAsset.downloadUrl.contains("v1.9.65/OpenManager-v1.9.65-release.apk"))
        assertTrue(parsed.body.contains("Word Reader") || parsed.body.contains("DOCX support"))
        assertFalse(parsed.body.contains("PDF Reader"))
        assertFalse(parsed.body.contains("PDF viewer"))
    }

    @Test
    fun atomFeedSkipsATagWhoseApkIsNotUploadedYet() {
        // GitHub's feed lists a tag pushed a few minutes ago while its release still builds: its
        // APK link answers 404 (3.0.4 "da error al descargarla").
        val atom = """
            <feed>
              <entry>
                <id>tag:github.com,2008:Repository/1438677536/v3.0.4</id>
                <title>v3.0.4</title>
                <link rel="alternate" type="text/html" href="https://github.com/uamo11/OpenManager/releases/tag/v3.0.4"/>
                <content type="html"></content>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1438677536/v3.0.3</id>
                <title>OpenManager v3.0.3</title>
                <link rel="alternate" type="text/html" href="https://github.com/uamo11/OpenManager/releases/tag/v3.0.3"/>
                <content type="html">&lt;p&gt;Uninstall&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val published = UpdateChecker.parseReleaseAtomFeed(atom, isDebug = false, currentVersion = "3.0.2") {
            it.version != "3.0.4"
        }
        assertEquals("3.0.3", published!!.version)
        assertTrue(published.targetAsset.downloadUrl.endsWith("v3.0.3/OpenManager-v3.0.3-release.apk"))
        assertNull(UpdateChecker.parseReleaseAtomFeed(atom, isDebug = false, currentVersion = "3.0.2") { false })
        // Without the check (tests, old behavior) the newest tag wins.
        assertEquals("3.0.4", UpdateChecker.parseReleaseAtomFeed(atom, isDebug = false, currentVersion = "3.0.2")!!.version)
    }

    @Test
    fun testCleanReleaseNotesStripsOldReleasesAndMarkdownClutter() {
        val rawNotes = """
            # OpenManager v1.9.67: UI Scale and Inset Fixes

            ### 📐 Insets
            - **Navigation Bar**:
              - Automatically insets buttons above 3-button bar `navigationBars().bottom`
              - Preserves [<] [>] [+] [⇆] [↑]

            ---

            # OpenManager v1.9.66: Old Update
            - Old feature from previous release
        """.trimIndent()

        val clean = UpdateChecker.cleanReleaseNotes(rawNotes)
        // Redundant top title stripped
        assertFalse(clean.contains("# OpenManager v1.9.67"))
        // Markdown headings converted
        assertTrue(clean.contains("📐 Insets:"))
        // Bold stripped
        assertTrue(clean.contains("• Navigation Bar:"))
        // Backticks stripped
        assertTrue(clean.contains("navigationBars().bottom"))
        // [<] [>] preserved!
        assertTrue(clean.contains("[<] [>] [+] [⇆] [↑]"))
        // Sub-bullets formatted
        assertTrue(clean.contains("   ▫ Automatically insets"))
        // Old release (v1.9.66) completely excluded!
        assertFalse(clean.contains("OpenManager v1.9.66"))
        assertFalse(clean.contains("Old feature"))
    }

    @Test
    fun testCleanHtmlToMarkdown() {
        val html = "<h1>Title</h1><p>Paragraph with <strong>bold</strong> and <code>code</code></p><ul><li>Item 1</li><li>Item 2</li></ul>"
        val md = UpdateChecker.cleanHtmlToMarkdown(html)
        assertTrue(md.contains("# Title"))
        assertTrue(md.contains("**bold**"))
        assertTrue(md.contains("`code`"))
        assertTrue(md.contains("- Item 1"))
        assertTrue(md.contains("- Item 2"))
    }

    @Test
    fun testFormatSize() {
        assertEquals("0 B", UpdateChecker.formatSize(0L))
        assertEquals("1.0 KB", UpdateChecker.formatSize(1024L))
        assertEquals("1.0 MB", UpdateChecker.formatSize(1024L * 1024L))
        val formatted = UpdateChecker.formatSize(36879410L)
        assertTrue("Formatted size should be around 35.2 MB, was $formatted", formatted.contains("MB"))
    }

    private fun resolveMainFile(relPath: String): File {
        val f1 = File("src/main/$relPath")
        return if (f1.exists()) f1 else File("app/src/main/$relPath")
    }

    @Test
    fun testAutoUpdateDefaultIsOnAndToggleableInSettings() {
        val prefsFile = resolveMainFile("res/values/donottranslate_prefs.xml")
        assertTrue("donottranslate_prefs.xml must exist", prefsFile.exists())
        val prefsXml = prefsFile.readText()
        assertTrue(
            "pref_default_value_auto_check_updates must default to true",
            prefsXml.contains("<bool name=\"pref_default_value_auto_check_updates\">true</bool>")
        )

        val settingsFile = resolveMainFile("res/xml/settings.xml")
        assertTrue("settings.xml must exist", settingsFile.exists())
        val settingsXml = settingsFile.readText()
        assertTrue(
            "Settings must expose SwitchPreferenceCompat for pref_key_auto_check_updates",
            settingsXml.contains("<SwitchPreferenceCompat") &&
                settingsXml.contains("@string/pref_key_auto_check_updates")
        )
    }

    @Test
    fun testShouldNotifyAutoUpdateRespectsSkippedVersionOnlyOnAutoChecks() {
        // Older or equal never notifies
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("1.9.73", "1.9.73", null, isManual = false))
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("1.9.72", "1.9.73", null, isManual = true))

        // Skipped version suppresses auto check, but manual check still notifies
        assertFalse(UpdateChecker.shouldNotifyAutoUpdate("1.9.74", "1.9.73", "1.9.74", isManual = false))
        assertTrue(UpdateChecker.shouldNotifyAutoUpdate("1.9.74", "1.9.73", "1.9.74", isManual = true))

        // Newer release beyond skipped version resumes auto notification
        assertTrue(UpdateChecker.shouldNotifyAutoUpdate("1.9.75", "1.9.73", "1.9.74", isManual = false))
    }

    @Test
    fun testResolveDownloadResumeHandles206Partial200FullAnd416Reset() {
        val partial = UpdateChecker.resolveDownloadResume(HttpURLConnection.HTTP_PARTIAL, 1024L * 1024L)
        assertTrue(partial.append)
        assertFalse(partial.resetTempBeforeRetry)
        assertEquals(1024L * 1024L, partial.startOffset)

        val full = UpdateChecker.resolveDownloadResume(HttpURLConnection.HTTP_OK, 1024L)
        assertFalse(full.append)
        assertFalse(full.resetTempBeforeRetry)
        assertEquals(0L, full.startOffset)

        val reset = UpdateChecker.resolveDownloadResume(416, 4096L)
        assertFalse(reset.append)
        assertTrue(reset.resetTempBeforeRetry)
        assertEquals(0L, reset.startOffset)
    }

    @Test
    fun testZipHeaderMagicAndEtaFormatting() {
        assertTrue(UpdateChecker.hasZipLocalFileHeaderMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(UpdateChecker.hasZipLocalFileHeaderMagic(byteArrayOf(0x3C, 0x68, 0x74, 0x6D)))
        assertFalse(UpdateChecker.hasZipLocalFileHeaderMagic(byteArrayOf(0x50, 0x4B, 0x03), readCount = 3))

        assertEquals("--s", UpdateChecker.formatEtaSeconds(1000L, 0L))
        assertEquals("10s", UpdateChecker.formatEtaSeconds(10_000L, 1_000L))
        assertEquals("1m 5s", UpdateChecker.formatEtaSeconds(65_000L, 1_000L))
        assertEquals("1h 1m", UpdateChecker.formatEtaSeconds(3_660_000L, 1_000L))
    }

    @Test
    fun updatesGoToThePlatformInstallerNotToOpenManager() {
        assertEquals(
            "com.google.android.packageinstaller",
            UpdateChecker.pickInstaller(listOf("com.other.apkviewer", "com.google.android.packageinstaller"))
        )
        assertEquals("com.miui.packageinstaller", UpdateChecker.pickInstaller(listOf("x.y", "com.miui.packageinstaller")))
        assertEquals(null, UpdateChecker.pickInstaller(emptyList()))
    }

    @Test
    fun autoCheckRunsAgainSoonAfterALastCheck() {
        val now = 1_800_000_000_000L
        val pause = UpdateChecker.AUTO_CHECK_COOLDOWN_MS
        assertTrue(UpdateChecker.isAutoCheckDue(0L, now))
        assertFalse(UpdateChecker.isAutoCheckDue(now - 60_000L, now))
        assertTrue(UpdateChecker.isAutoCheckDue(now - pause, now))
        // A release published an hour after the last check is still found when the app is opened.
        assertTrue(UpdateChecker.isAutoCheckDue(now - 60 * 60_000L, now))
        assertTrue(pause <= 30 * 60_000L)
        // The clock went backwards: check instead of waiting until it catches up.
        assertTrue(UpdateChecker.isAutoCheckDue(now + 60 * 60_000L, now))
    }

    /** Holding "Check for updates" sets how often: every opening, or every 1, 2, 3 or 7 days. */
    @Test
    fun autoCheckWaitsTheChosenNumberOfDays() {
        val now = 1_800_000_000_000L
        val hour = 3_600_000L
        val twoDays = UpdateChecker.autoCheckIntervalMs(48)
        assertEquals(48 * hour, twoDays)
        assertFalse(UpdateChecker.isAutoCheckDue(now - 47 * hour, now, twoDays))
        assertTrue(UpdateChecker.isAutoCheckDue(now - 48 * hour, now, twoDays))
        // "Every time the app opens" keeps the short pause between two openings.
        assertEquals(UpdateChecker.AUTO_CHECK_COOLDOWN_MS, UpdateChecker.autoCheckIntervalMs(0))
        assertTrue(UpdateChecker.isAutoCheckDue(now - 60 * 60_000L, now, UpdateChecker.autoCheckIntervalMs(0)))
        // Never checked, or the clock went back: check now whatever the frequency.
        assertTrue(UpdateChecker.isAutoCheckDue(0L, now, UpdateChecker.autoCheckIntervalMs(168)))
        assertTrue(UpdateChecker.isAutoCheckDue(now + hour, now, UpdateChecker.autoCheckIntervalMs(168)))
        assertTrue(UpdateChecker.AUTO_CHECK_INTERVAL_HOURS.contentEquals(intArrayOf(0, 24, 48, 72, 168)))
    }
}
