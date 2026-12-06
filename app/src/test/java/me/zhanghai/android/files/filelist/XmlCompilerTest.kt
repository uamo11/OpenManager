/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.file.AxmlDecoder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipFile

class XmlCompilerTest {

    private val manifest = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            android:versionCode="15" android:versionName="3.0" package="com.example.edit">
            <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="33" />
            <application android:theme="@android:style/Theme.Material.NoActionBar"
                android:debuggable="true" android:largeHeap="true">
                <activity android:name=".MainActivity" android:exported="true"
                    android:configChanges="orientation|screenSize|uiMode">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                        <category android:name="android.intent.category.LAUNCHER" />
                    </intent-filter>
                </activity>
            </application>
        </manifest>
    """.trimIndent()

    @Test
    fun textManifestCompilesToBinaryXmlWithFrameworkIds() {
        val dir = Files.createTempDirectory("xmlc").toFile()
        try {
            val table = XmlCompiler.loadTable(dir)
            val bytes = XmlCompiler.compile(manifest, table)
            assertTrue(AxmlDecoder.isAxml(bytes))
            assertFalse(XmlCompiler.isTextXml(bytes))
            val back = XmlCompiler.decompile(bytes, table)
            for (part in listOf(
                "android:versionCode=\"15\"", "android:targetSdkVersion=\"33\"",
                "@android:style/Theme.Material.NoActionBar", "android:debuggable=\"true\"",
                "orientation|screenSize|uiMode", "android.intent.action.MAIN"
            )) {
                assertTrue(part, back.contains(part))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rawXmlIsCopiedAndBrokenSmaliStopsTheBuild() {
        val dir = Files.createTempDirectory("xmlc").toFile()
        try {
            val project = File(dir, "project").apply { mkdirs() }
            val table = XmlCompiler.loadTable(project)
            File(project, "AndroidManifest.xml.orig").writeBytes(XmlCompiler.compile(manifest, table))
            File(project, "AndroidManifest.xml").writeText(manifest, StandardCharsets.UTF_8)
            File(project, "apktool.yml").writeText("version: 2.9.3\n")
            val keep = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<resources xmlns:tools=\"http://schemas.android.com/tools\"\n" +
                "    tools:keep=\"@string/firebase_common_keep\" />\n"
            File(project, "res/raw").mkdirs()
            File(project, "res/raw/firebase_common_keep.xml").writeText(keep, StandardCharsets.UTF_8)
            val apk = File(dir, "out.apk")
            ApktoolEngine.recompileApk(project, apk, ApktoolEngine.RecompileOptions(forceOverwrite = true))
            val raw = ZipFile(apk).use { zip -> zip.getInputStream(zip.getEntry("res/raw/firebase_common_keep.xml")).readBytes() }
            assertTrue("res/raw goes in byte for byte", raw.contentEquals(keep.toByteArray(StandardCharsets.UTF_8)))

            // Smali that does not assemble: an error, never an APK without classes.dex.
            File(project, "smali/a").mkdirs()
            File(project, "smali/a/B.smali").writeText(
                ".class public La/B;\n.super Ljava/lang/Object;\n.method public x()V\n    not-an-instruction v0\n.end method\n",
                StandardCharsets.UTF_8
            )
            apk.delete()
            val failed = try {
                ApktoolEngine.recompileApk(project, apk, ApktoolEngine.RecompileOptions(forceOverwrite = true))
                null
            } catch (e: java.io.IOException) {
                e
            }
            assertTrue("broken smali fails the build", failed?.message?.contains("classes.dex") == true)
            assertFalse("no APK is written", apk.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anEditedManifestGoesIntoTheApkCompiled() {
        val dir = Files.createTempDirectory("xmlc").toFile()
        try {
            val project = File(dir, "project").apply { mkdirs() }
            val table = XmlCompiler.loadTable(project)
            // As decompiled: the text manifest next to its original binary (.orig), then edited.
            File(project, "AndroidManifest.xml.orig").writeBytes(XmlCompiler.compile(manifest, table))
            File(project, "AndroidManifest.xml").writeText(
                manifest.replace("android:versionName=\"3.0\"", "android:versionName=\"3.1-edited\""),
                StandardCharsets.UTF_8
            )
            File(project, "apktool.yml").writeText("version: 2.9.3\n")
            val apk = File(dir, "out.apk")
            ApktoolEngine.recompileApk(project, apk, ApktoolEngine.RecompileOptions(forceOverwrite = true))
            val inApk = ZipFile(apk).use { zip -> zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes() }
            assertTrue("the manifest in the APK is binary XML", AxmlDecoder.isAxml(inApk))
            assertTrue(XmlCompiler.decompile(inApk, table).contains("android:versionName=\"3.1-edited\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun textXmlIsToldFromBinary() {
        assertTrue(XmlCompiler.isTextXml("﻿\n  <manifest/>".toByteArray()))
        assertTrue(XmlCompiler.isCompiledXmlPath("AndroidManifest.xml"))
        assertTrue(XmlCompiler.isCompiledXmlPath("res/layout/main.xml"))
        assertFalse(XmlCompiler.isCompiledXmlPath("assets/config.xml"))
        // res/raw is copied as it is (a firebase keep file with tools:keep failed the rebuild).
        assertFalse(XmlCompiler.isCompiledXmlPath("res/raw/firebase_common_keep.xml"))
        assertFalse(XmlCompiler.isCompiledXmlPath("res/raw-v21/keep.xml"))
        assertTrue(XmlCompiler.isCompiledXmlPath("res/rawish/a.xml"))
    }
}
