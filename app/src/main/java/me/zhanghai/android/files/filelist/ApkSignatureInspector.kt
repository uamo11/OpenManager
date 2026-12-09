/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

/**
 * What an APK is signed with and protected by, read from the file itself (a417, a419): the
 * framework's getPackageArchiveInfo() gives no signer at all when it cannot verify the APK, which
 * showed signed APKs as "Unsigned". Like MT Manager: the schemes present, the signer certificate,
 * and the packer its native libraries or assets give away.
 */
object ApkSignatureInspector {

    class Info(
        /** "V1", "V2", "V3", "V3.1", in that order; empty when unsigned. */
        val schemes: List<String>,
        /** The certificate the APK is signed with (the v3/v2 signer before the v1 one). */
        val certificate: X509Certificate?,
        /** Names of the protections found, e.g. "PairIP (Google)". */
        val protections: List<String>
    ) {
        val certificateSha256: String?
            get() = certificate?.let { sha256Hex(it.encoded) }
    }

    private const val EOCD_MAGIC = 0x06054b50
    private const val CD_MAGIC = 0x02014b50
    private const val V2_ID = 0x7109871a
    private const val V3_ID = 0xf05368c0.toInt()
    private const val V31_ID = 0x1b93ad61

    fun inspect(file: File): Info {
        RandomAccessFile(file, "r").use { raf ->
            val (cdOffset, cdSize) = findCentralDirectory(raf) ?: return Info(emptyList(), null, emptyList())
            val names = readEntryNames(raf, cdOffset, cdSize)
            val blocks = readSigningBlock(raf, cdOffset)

            val schemes = ArrayList<String>(4)
            val v1Signature = names.firstOrNull { isV1SignatureFile(it) }
            val hasSf = names.any { it.startsWith("META-INF/", true) && it.endsWith(".SF", true) && it.count { c -> c == '/' } == 1 }
            if (v1Signature != null && hasSf) schemes += "V1"
            if (V2_ID in blocks) schemes += "V2"
            if (V3_ID in blocks) schemes += "V3"
            if (V31_ID in blocks) schemes += "V3.1"

            val certificate = blocks[V31_ID]?.let { firstCertificate(it) }
                ?: blocks[V3_ID]?.let { firstCertificate(it) }
                ?: blocks[V2_ID]?.let { firstCertificate(it) }
                ?: v1Signature?.let { v1Certificate(file, it) }
            return Info(schemes, certificate, detectProtections(names))
        }
    }

    private fun isV1SignatureFile(name: String): Boolean {
        if (!name.startsWith("META-INF/", true) || name.count { it == '/' } != 1) return false
        val upper = name.uppercase()
        return upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC")
    }

    private fun findCentralDirectory(raf: RandomAccessFile): Pair<Long, Long>? {
        val length = raf.length()
        if (length < 22) return null
        val tailSize = minOf(length, 22L + 0xFFFF).toInt()
        val tail = ByteArray(tailSize)
        raf.seek(length - tailSize)
        raf.readFully(tail)
        val buf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        for (i in tailSize - 22 downTo 0) {
            if (buf.getInt(i) != EOCD_MAGIC) continue
            val cdSize = buf.getInt(i + 12).toLong() and 0xFFFFFFFFL
            val cdOffset = buf.getInt(i + 16).toLong() and 0xFFFFFFFFL
            if (cdOffset + cdSize <= length - tailSize + i) return cdOffset to cdSize
        }
        return null
    }

    private fun readEntryNames(raf: RandomAccessFile, cdOffset: Long, cdSize: Long): List<String> {
        if (cdSize <= 0 || cdSize > 64L * 1024 * 1024) return emptyList()
        val cd = ByteArray(cdSize.toInt())
        raf.seek(cdOffset)
        raf.readFully(cd)
        val buf = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        val names = ArrayList<String>()
        var pos = 0
        while (pos + 46 <= cd.size && buf.getInt(pos) == CD_MAGIC) {
            val nameLength = buf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLength = buf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLength = buf.getShort(pos + 32).toInt() and 0xFFFF
            if (pos + 46 + nameLength > cd.size) break
            names += String(cd, pos + 46, nameLength, Charsets.UTF_8)
            pos += 46 + nameLength + extraLength + commentLength
        }
        return names
    }

    /** The APK Signing Block's id-value pairs (the block sits right before the central directory). */
    private fun readSigningBlock(raf: RandomAccessFile, cdOffset: Long): Map<Int, ByteBuffer> {
        if (cdOffset < 32) return emptyMap()
        val footer = ByteArray(24)
        raf.seek(cdOffset - 24)
        raf.readFully(footer)
        val f = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN)
        if (f.getLong(8) != 0x20676953204b5041L || f.getLong(16) != 0x3234206b636f6c42L) return emptyMap()
        val blockSize = f.getLong(0)
        if (blockSize < 24 || blockSize > 64L * 1024 * 1024 || blockSize + 8 > cdOffset) return emptyMap()
        val block = ByteArray(blockSize.toInt() - 24)
        raf.seek(cdOffset - blockSize)
        raf.readFully(block)
        val buf = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val pairs = HashMap<Int, ByteBuffer>()
        var pos = 0
        while (pos + 12 <= block.size) {
            val length = buf.getLong(pos)
            if (length < 4 || pos + 8 + length > block.size) break
            val id = buf.getInt(pos + 8)
            val value = ByteBuffer.wrap(block, pos + 12, (length - 4).toInt()).slice().order(ByteOrder.LITTLE_ENDIAN)
            pairs.putIfAbsent(id, value)
            pos += 8 + length.toInt()
        }
        return pairs
    }

    private fun ByteBuffer.lengthPrefixed(): ByteBuffer {
        val length = int
        require(length in 0..remaining()) { "bad length" }
        val slice = slice().order(ByteOrder.LITTLE_ENDIAN)
        slice.limit(length)
        position(position() + length)
        return slice
    }

    /** First certificate of the first signer of a v2/v3 block, not verified. */
    private fun firstCertificate(value: ByteBuffer): X509Certificate? = try {
        val signers = value.duplicate().order(ByteOrder.LITTLE_ENDIAN).lengthPrefixed()
        val signer = signers.lengthPrefixed()
        val signedData = signer.lengthPrefixed()
        signedData.lengthPrefixed() // digests
        val certificates = signedData.lengthPrefixed()
        val der = certificates.lengthPrefixed()
        val bytes = ByteArray(der.remaining()).also { der.get(it) }
        CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
    } catch (_: Exception) {
        null
    }

    private fun v1Certificate(file: File, entryName: String): X509Certificate? = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(entryName) ?: return null
            val pkcs7 = zip.getInputStream(entry).use { it.readBytes() }
            CertificateFactory.getInstance("X.509").generateCertificates(pkcs7.inputStream())
                .filterIsInstance<X509Certificate>().firstOrNull()
        }
    } catch (_: Exception) {
        null
    }

    /** Packers, by the files they ship (names as MT Manager and APKiD give them). */
    private val PROTECTIONS = listOf(
        "PairIP (Google)" to listOf("libpairipcore.so"),
        "360 Jiagu" to listOf("libjiagu.so", "libjiagu_a64.so", "libjiagu_x86.so", "libjiagu_x64.so", "libprotectClass.so"),
        "Tencent Legu" to listOf("libshella-", "libshellx-", "libshell-super.", "libxgVipSecurity.so", "tencent_stub"),
        "Bangcle" to listOf("libsecexe.so", "libsecmain.so", "libSecShell.so", "bangcle_classes"),
        "SecNeo (DexHelper)" to listOf("libDexHelper.so", "libDexHelper-x86.so"),
        "Ijiami" to listOf("libexec.so", "libexecmain.so", "ijiami.dat", "ijiami.ajm"),
        "Baidu" to listOf("libbaiduprotect.so", "baiduprotect"),
        "Alibaba" to listOf("libmobisec.so", "aliprotect.dat"),
        "NetEase Yidun" to listOf("libnesec.so", "nesec.dat"),
        "DexProtector" to listOf("libdexprotector.", "classes.dex.dat", "dp.arm.so.dat", "dp.arm-v7.so.dat"),
        "AppSealing" to listOf("libcovault-appsec.so", "sealed1.dex"),
        "Kiwisec" to listOf("libkwscmm.so", "libkwscr.so", "libkwslinker.so"),
        "Virbox" to listOf("libvdog.so", "virbox"),
        "Promon Shield" to listOf("libshield.so"),
        "Appdome" to listOf("appdome"),
    )

    fun detectProtections(entryNames: List<String>): List<String> {
        val found = LinkedHashSet<String>()
        for (name in entryNames) {
            val base = name.substringAfterLast('/')
            for ((protection, markers) in PROTECTIONS) {
                if (protection in found) continue
                if (markers.any { marker -> matches(name, base, marker) }) found += protection
            }
        }
        return found.toList()
    }

    private fun matches(name: String, base: String, marker: String): Boolean = when {
        marker.endsWith(".so") || marker.endsWith(".dat") || marker.endsWith(".ajm") || marker.endsWith(".dex") ->
            base.equals(marker, true)
        marker.endsWith("-") || marker.endsWith(".") -> base.startsWith(marker, true)
        else -> name.contains(marker, true)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
}
