/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import me.zhanghai.android.files.file.AbxXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.security.SecureRandom

class SsaidTest {

    private val userKey = "8485CE8EBF4C867F55A20C5D97AEF6CA55188CCE1D0C2402E76B5E3AFDBEF0CA"

    private fun setting(id: Int, uid: String, value: String, pkg: String, sysSet: Boolean): AbxXml.Element =
        AbxXml.Element("setting").apply {
            attributes += AbxXml.Attribute("id", AbxXml.TYPE_INT, id)
            attributes += AbxXml.Attribute("name", AbxXml.TYPE_STRING_INTERNED, uid)
            attributes += AbxXml.Attribute("value", AbxXml.TYPE_STRING, value)
            attributes += AbxXml.Attribute("package", AbxXml.TYPE_STRING_INTERNED, pkg)
            attributes += AbxXml.Attribute("defaultValue", AbxXml.TYPE_STRING, value)
            attributes += AbxXml.Attribute(
                "defaultSysSet", if (sysSet) AbxXml.TYPE_BOOLEAN_TRUE else AbxXml.TYPE_BOOLEAN_FALSE, sysSet
            )
            attributes += AbxXml.Attribute("tag", AbxXml.TYPE_STRING_INTERNED, "null")
        }

    /** Like Android 12's file: <settings> with the userkey and two apps, then <namespaceHashes/>. */
    private fun abxFile(): ByteArray {
        val settings = AbxXml.Element("settings").apply {
            attributes += AbxXml.Attribute("version", AbxXml.TYPE_INT, -1)
            children += setting(0, "userkey", userKey, "android", true)
            children += setting(1, "10105", "fad23cfb03942a80", "com.y.om", false)
            children += setting(2, "2000", "1111222233334444", "com.android.shell", false)
        }
        return AbxXml.write(AbxXml.Document(mutableListOf(settings, AbxXml.Element("namespaceHashes"))))
    }

    private val plainFile = """
        <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
        <settings version="-1">
        <setting id="0" name="userkey" value="$userKey" package="android" defaultValue="$userKey" defaultSysSet="true" tag="null" />
        <setting id="1" name="10105" value="fad23cfb03942a80" package="com.y.om" defaultValue="fad23cfb03942a80" defaultSysSet="false" tag="null" />
        <setting id="2" name="2000" value="1111222233334444" package="com.android.shell" defaultValue="1111222233334444" defaultSysSet="false" tag="null" />
        </settings>
    """.trimIndent().toByteArray()

    @Test
    fun abxChangesOnlyTheTargetAppsValueAndDefault() {
        val original = abxFile()
        val changed = Ssaid.withValue(original, "10105", "0123456789abcdef")
        val entries = Ssaid.parse(changed).associate { it.packageName to it.value }
        assertEquals("0123456789abcdef", entries["com.y.om"])
        assertEquals("1111222233334444", entries["com.android.shell"])
        assertEquals(2, entries.size)
        val om = AbxXml.parse(changed).root!!.elements("setting").single { it.attribute("name")!!.text == "10105" }
        assertEquals("0123456789abcdef", om.attribute("defaultValue")!!.text)
        assertEquals("false", om.attribute("defaultSysSet")!!.text)
        // Everything else, userkey included, is the same tree.
        val before = AbxXml.toXml(AbxXml.parse(original)).lines()
        val after = AbxXml.toXml(AbxXml.parse(changed)).lines()
        assertEquals(before.size, after.size)
        val diff = before.indices.filter { before[it] != after[it] }
        assertEquals(1, diff.size)
        assertTrue(after[diff[0]].contains("name=\"10105\""))
        assertTrue(after.any { it.contains(userKey) })
    }

    @Test
    fun plainXmlChangesOnlyTheTargetLine() {
        val changed = String(Ssaid.withValue(plainFile, "10105", "0123456789abcdef"))
        val before = String(plainFile).lines()
        val after = changed.lines()
        assertEquals(before.size, after.size)
        val diff = before.indices.filter { before[it] != after[it] }
        assertEquals(listOf(3), diff)
        assertEquals(before[3].replace("fad23cfb03942a80", "0123456789abcdef"), after[3])
    }

    @Test
    fun refusesBadValuesTheUserkeyAndUnknownApps() {
        for ((uid, value) in listOf(
            "10105" to "0123456789ABCDEF", "10105" to "0123", "userkey" to "0123456789abcdef",
            "99999" to "0123456789abcdef"
        )) {
            try {
                Ssaid.withValue(abxFile(), uid, value)
                fail("$uid=$value accepted")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun newValuesAreSixteenLowerCaseHexDigits() {
        val random = SecureRandom()
        repeat(50) { assertTrue(Ssaid.isValidValue(Ssaid.newValue(random))) }
        assertFalse(Ssaid.isValidValue("fad23cfb03942a8"))
    }

    @Test
    fun writeCommandKeepsMetadataAndRunsInASubshell() {
        val cmd = Ssaid.writeCommand(0, "/data/user/0/com.y.om/cache/ssaid.new", "ab12")
        assertTrue(cmd.startsWith("(\n") && cmd.endsWith("\n)"))
        assertTrue(cmd.contains("F='/data/system/users/0/settings_ssaid.xml'"))
        for (part in listOf("stat -c %u:%g", "stat -c %a", "ls -Z", "chown", "chmod", "chcon", "mv -f", "'ab12'", ".bak")) {
            assertTrue(part, cmd.contains(part))
        }
        // Written and checked next to the file before the rename.
        assertTrue(cmd.indexOf("sha256sum \"\$N\"") < cmd.indexOf("mv -f"))
    }
}
