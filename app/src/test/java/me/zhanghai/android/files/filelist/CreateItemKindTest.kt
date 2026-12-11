/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import me.zhanghai.android.files.filelist.CreateItemDialogFragment.Kind
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class CreateItemKindTest {

    @Test
    fun theNameSaysWhatIsCreated() {
        assertEquals(Kind.DIRECTORY, CreateItemDialogFragment.kindOf("g"))
        assertEquals(Kind.FILE, CreateItemDialogFragment.kindOf("g.txt"))
        assertEquals(Kind.FILE, CreateItemDialogFragment.kindOf(".nomedia"))
        assertEquals(Kind.JKS, CreateItemDialogFragment.kindOf("release.jks"))
        assertEquals(Kind.JKS, CreateItemDialogFragment.kindOf("debug.KEYSTORE"))
        assertEquals(Kind.BKS, CreateItemDialogFragment.kindOf("g.bks"))
        assertEquals(Kind.EMPTY_ZIP, CreateItemDialogFragment.kindOf("g.zip"))
    }

    @Test
    fun theEmptyZipIsAValidZip() {
        ZipInputStream(ByteArrayInputStream(CreateItemDialogFragment.EMPTY_ZIP)).use {
            assertEquals(null, it.nextEntry)
        }
    }
}
