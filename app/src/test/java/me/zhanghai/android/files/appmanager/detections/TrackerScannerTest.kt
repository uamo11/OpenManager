/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.detections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TrackerScannerTest {

    /** A DEX with only a header, string_ids, type_ids and the strings, in the usual order. */
    private fun dex(vararg typeNames: String): ByteArray {
        val strings = typeNames.toList() + "unrelated string"
        val headerSize = 0x70
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + strings.size * 4
        var dataOff = typeIdsOff + typeNames.size * 4
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        // Strings stored in reverse to check that reading follows file order, not index order.
        for (i in strings.indices.reversed()) {
            offsets[i] = dataOff + data.size()
            val bytes = strings[i].toByteArray()
            data.write(bytes.size) // uleb128 of a short length
            data.write(bytes)
            data.write(0)
        }
        val total = dataOff + data.size()
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n035\u0000".toByteArray())
        buf.putInt(0x38, strings.size); buf.putInt(0x3C, stringIdsOff)
        buf.putInt(0x40, typeNames.size); buf.putInt(0x44, typeIdsOff)
        buf.position(stringIdsOff); offsets.forEach { buf.putInt(it) }
        buf.position(typeIdsOff); typeNames.indices.forEach { buf.putInt(it) }
        buf.position(dataOff); buf.put(data.toByteArray())
        return buf.array()
    }

    @Test
    fun readsEveryClassName() {
        val classes = mutableListOf<String>()
        TrackerScanner.classesOfDex(
            ByteArrayInputStream(dex(
                "Lcom/google/firebase/analytics/FirebaseAnalytics;",
                "Lcom/example/app/MainActivity;",
                "I",
                "[Ljava/lang/String;",
                "LNoPackage;"
            ))
        ) { classes += it }
        assertEquals(
            setOf("com.google.firebase.analytics.FirebaseAnalytics", "com.example.app.MainActivity", "NoPackage"),
            classes.toSet()
        )
    }

    @Test
    fun matchesExodusSignaturesAsPrefixes() {
        val index = TrackerScanner.Index(TrackerScanner.parseList("""
            {"trackers": [
              {"id": 49, "name": "Google Firebase Analytics", "categories": ["Analytics"],
               "signatures": ["com.google.android.gms.measurement", "com.google.firebase.analytics.FirebaseAnalytics"]},
              {"id": 2, "name": "Facebook Ads", "signatures": ["com.facebook.ads."]},
              {"id": 3, "name": "AppsFlyer", "signatures": ["com.appsflyer"]}
            ]}
        """.trimIndent()))
        val found = HashSet<Int>()
        listOf(
            "com.google.firebase.analytics.FirebaseAnalytics",
            "com.google.firebase.analytics.FirebaseAnalytics${'$'}Param", // inner classes are separate names
            "com.facebook.ads.internal.Foo",
            "com.appsflyerx.Fake", // a longer name, not the package
            "com.example.App"
        ).forEach { index.matchClass(it, found) }
        assertEquals(setOf(49, 2), found)
        assertEquals("Google Firebase Analytics", index.byId[49]!!.name)
    }

    @Test
    fun rejectsWhatIsNotADex() {
        assertTrue(runCatching {
            TrackerScanner.classesOfDex(ByteArrayInputStream(ByteArray(0x70))) {}
        }.isFailure)
    }
}
