/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.util.Base64

class SigningKeysTest {

    @Test
    fun readsAnAospPairAndChecksItIsOne() {
        val (key, cert) = ApkSignerHelper.getTestKeyPair()
        // As AOSP ships them: the key as PKCS#8 DER (.pk8), the certificate as PEM (.x509.pem).
        val pem = "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cert.encoded) +
            "\n-----END CERTIFICATE-----\n"
        val readKey = SigningKeys.readPrivateKey(key.encoded)
        val readCert = SigningKeys.readCertificate(pem.toByteArray())
        assertEquals(cert, readCert)
        assertTrue(SigningKeys.matches(readKey, readCert))
        // A DER certificate (.x509.der / .crt) reads too.
        assertEquals(cert, SigningKeys.readCertificate(cert.encoded))
    }

    @Test
    fun aKeyOfAnotherPairIsRefused() {
        val (_, cert) = ApkSignerHelper.getTestKeyPair()
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertFalse(SigningKeys.matches(other.private, cert))
    }

    @Test
    fun notAKeyIsAnError() {
        try {
            SigningKeys.readPrivateKey("not a key".toByteArray())
            fail("accepted")
        } catch (_: IOException) {
        }
    }

    @Test
    fun findsTheCertificateNextToTheKey() {
        val dir = Files.createTempDirectory("keys").toFile()
        try {
            val pk8 = java.io.File(dir, "release.pk8").apply { writeText("k") }
            val pem = java.io.File(dir, "release.x509.pem").apply { writeText("c") }
            assertEquals(pem, SigningKeys.findCertificateFor(pk8))
            assertEquals(pk8, SigningKeys.findKeyFor(pem))
        } finally {
            dir.deleteRecursively()
        }
    }
}
