/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import com.android.apksig.ApkVerifier
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** a417, a419: signed APKs were shown as "Unsigned" and PairIP as no protection. */
class ApkSignatureInspectorTest {

    @Test
    fun schemesSignerAndPackerComeFromTheFile() {
        val dir = Files.createTempDirectory("apksig").toFile()
        try {
            val apk = File(dir, "base.apk")
            ApkModule().use { module ->
                val manifest = AndroidManifestBlock.empty()
                manifest.packageName = "com.example.pairip"
                manifest.setVersionCode(1)
                manifest.setMinSdkVersion(24)
                manifest.setTargetSdkVersion(34)
                module.setManifest(manifest)
                module.setTableBlock(TableBlock().apply { newPackage(0x7f, "com.example.pairip"); refresh() })
                module.add(ByteInputSource("dex\n035\u0000".toByteArray(), "classes.dex"))
                module.add(ByteInputSource(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()),
                    "lib/arm64-v8a/libpairipcore.so"))
                module.writeApk(apk)
            }
            val unsigned = ApkSignatureInspector.inspect(apk)
            assertEquals(emptyList<String>(), unsigned.schemes)
            assertEquals(null, unsigned.certificate)
            assertEquals(listOf("PairIP (Google)"), unsigned.protections)

            val bundle = File(dir, "in.apks")
            ZipOutputStream(FileOutputStream(bundle)).use { zip ->
                zip.putNextEntry(ZipEntry("base.apk"))
                apk.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            val signedBundle = File(dir, "out.apks")
            assertEquals(1, ApkSignerHelper.signSplitBundleDirect(bundle, signedBundle))
            val signed = File(dir, "signed.apk")
            ZipFile(signedBundle).use { zip ->
                zip.getInputStream(zip.getEntry("base.apk")).use { input -> signed.outputStream().use { input.copyTo(it) } }
            }

            val info = ApkSignatureInspector.inspect(signed)
            assertEquals(listOf("V1", "V2", "V3"), info.schemes)
            assertEquals(listOf("PairIP (Google)"), info.protections)
            val verified = ApkVerifier.Builder(signed).build().verify()
            assertTrue(verified.isVerified)
            assertEquals(
                ApkSignatureInspector.sha256Hex(verified.signerCertificates[0].encoded),
                info.certificateSha256
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun packersAreFoundByTheirFiles() {
        assertEquals(
            listOf("360 Jiagu", "Tencent Legu"),
            ApkSignatureInspector.detectProtections(
                listOf("assets/libjiagu_a64.so", "lib/arm64-v8a/libshella-3.0.0.so", "lib/arm64-v8a/libnative.so")
            )
        )
        assertEquals(
            emptyList<String>(),
            ApkSignatureInspector.detectProtections(listOf("lib/arm64-v8a/libmain.so", "classes.dex", "assets/shell.txt"))
        )
    }
}
