/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmCloudTest {
    @Test
    fun readsTheAccountsOfRclone() {
        assertEquals(
            listOf(OmCloudAccount("Dropbox", "dropbox"), OmCloudAccount("Google Drive 2", "drive")),
            OmCloud.parseAccounts("Dropbox:        dropbox\nGoogle Drive 2: drive\nNOTICE: Config file not found\n\n")
        )
    }

    @Test
    fun aNameIsNeverAnOptionNorAnotherRemote() {
        for (name in listOf("Dropbox", "Google Drive", "me@mail.com", "a_b-c.d+e")) assertTrue(name, OmCloud.isValidName(name))
        for (name in listOf("", "-config", " a", "a ", "a:b", "a/b", "a\nb", "ñ", "a".repeat(41))) assertFalse(name, OmCloud.isValidName(name))
    }

    @Test
    fun errorsHaveNoDate() {
        assertEquals(
            "Failed to create file system for \"x:\": didn't find section",
            OmCloud.cleanError("2026/12/26 02:10:11 CRITICAL: Failed to create file system for \"x:\": didn't find section\n")
        )
    }
}
