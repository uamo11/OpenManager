/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Signatures imported from a `.pk8` key and its `.x509.pem` certificate (as MP Manager: tap the
 * key and it is ready, no keystore, alias or passwords). The pair is copied into the app's own
 * folder and the last one imported is used when signing.
 */
object SigningKeys {
    private const val DIR = "signing_keys"
    private const val PREF_SELECTED = "signing_key_selected"

    data class Imported(val name: String, val privateKey: PrivateKey, val certificate: X509Certificate)

    /** The certificate next to [pk8]: name.x509.pem, name.pem, then any single .pem/.crt there. */
    fun findCertificateFor(pk8: File): File? {
        val dir = pk8.parentFile ?: return null
        val base = pk8.name.substringBeforeLast('.')
        for (name in listOf("$base.x509.pem", "$base.pem", "$base.x509.der", "$base.crt", "$base.der")) {
            val f = File(dir, name)
            if (f.isFile) return f
        }
        val others = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".pem", true) || f.name.endsWith(".crt", true))
        }
        return others?.singleOrNull()
    }

    /** The key next to a certificate (name.x509.pem -> name.pk8). */
    fun findKeyFor(cert: File): File? {
        val dir = cert.parentFile ?: return null
        val base = cert.name.removeSuffix(".pem").removeSuffix(".x509").removeSuffix(".crt").removeSuffix(".der")
        return File(dir, "$base.pk8").takeIf { it.isFile }
    }

    @Throws(IOException::class)
    fun readPrivateKey(bytes: ByteArray): PrivateKey {
        val der = pemBody(bytes, "PRIVATE KEY") ?: bytes
        val spec = PKCS8EncodedKeySpec(der)
        for (alg in listOf("RSA", "EC", "DSA")) {
            try {
                return KeyFactory.getInstance(alg).generatePrivate(spec)
            } catch (_: Exception) {
            }
        }
        throw IOException("not an unencrypted PKCS#8 private key (.pk8)")
    }

    @Throws(IOException::class)
    fun readCertificate(bytes: ByteArray): X509Certificate =
        try {
            CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
        } catch (e: Exception) {
            throw IOException("not an X.509 certificate (.pem)", e)
        }

    /** The key really belongs to the certificate: a message signed with it verifies. */
    fun matches(privateKey: PrivateKey, certificate: X509Certificate): Boolean {
        val alg = when (privateKey.algorithm.uppercase()) {
            "RSA" -> "SHA256withRSA"
            "EC" -> "SHA256withECDSA"
            "DSA" -> "SHA256withDSA"
            else -> return false
        }
        return try {
            val message = "OpenManager signing key check".toByteArray()
            val signature = Signature.getInstance(alg).run {
                initSign(privateKey)
                update(message)
                sign()
            }
            Signature.getInstance(alg).run {
                initVerify(certificate.publicKey)
                update(message)
                verify(signature)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun pemBody(bytes: ByteArray, label: String): ByteArray? {
        val text = runCatching { String(bytes, Charsets.US_ASCII) }.getOrNull() ?: return null
        val begin = text.indexOf("-----BEGIN $label-----")
        if (begin < 0) return null
        val end = text.indexOf("-----END $label-----", begin)
        if (end < 0) return null
        val body = text.substring(begin + "-----BEGIN $label-----".length, end).filterNot { it.isWhitespace() }
        // android.util.Base64: java.util.Base64 needs API 26 (minSdk is 23).
        return runCatching { android.util.Base64.decode(body, android.util.Base64.DEFAULT) }.getOrNull()
    }

    private fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    /** Validates the pair and keeps a copy; it becomes the key used when signing. */
    @Throws(IOException::class)
    fun import(context: Context, pk8: File, cert: File): Imported {
        val keyBytes = pk8.readBytes()
        val certBytes = cert.readBytes()
        val privateKey = readPrivateKey(keyBytes)
        val certificate = readCertificate(certBytes)
        if (!matches(privateKey, certificate)) {
            throw IOException(context.getString(R.string.om_sign_import_mismatch))
        }
        val name = pk8.name.substringBeforeLast('.').ifEmpty { "key" }
        val d = dir(context)
        File(d, "$name.pk8").writeBytes(keyBytes)
        File(d, "$name.x509.pem").writeBytes(certBytes)
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(PREF_SELECTED, name).apply()
        return Imported(name, privateKey, certificate)
    }

    /** The imported signature used when signing, if any. */
    fun selected(context: Context): Imported? {
        val name = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_SELECTED, null) ?: return null
        val d = dir(context)
        val key = File(d, "$name.pk8")
        val cert = File(d, "$name.x509.pem")
        if (!key.isFile || !cert.isFile) return null
        return try {
            Imported(name, readPrivateKey(key.readBytes()), readCertificate(cert.readBytes()))
        } catch (_: IOException) {
            null
        }
    }

    /** Tap on a .pk8 (or its certificate): import it in one step. */
    fun showImportDialog(activity: Activity, file: File) {
        val isKey = file.name.endsWith(".pk8", true)
        val pk8 = if (isKey) file else findKeyFor(file)
        val cert = if (isKey) findCertificateFor(file) else file
        if (pk8 == null || cert == null) {
            Toast.makeText(
                activity,
                activity.getString(R.string.om_sign_import_no_pair, file.name),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.om_sign_import_title)
            .setMessage(activity.getString(R.string.om_sign_import_message, pk8.name, cert.name))
            .setPositiveButton(R.string.om_sign_import_ok) { _, _ ->
                try {
                    val imported = import(activity, pk8, cert)
                    if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                        android.util.Log.d("OMSignKeys", "Imported ${imported.name} ${imported.privateKey.algorithm}")
                    }
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.om_sign_imported_toast, imported.name),
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    if (me.zhanghai.android.files.BuildConfig.DEBUG) {
                        android.util.Log.d("OMSignKeys", "Import failed: ${e.message}")
                    }
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.om_sign_import_failed, e.message ?: e.javaClass.simpleName),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
