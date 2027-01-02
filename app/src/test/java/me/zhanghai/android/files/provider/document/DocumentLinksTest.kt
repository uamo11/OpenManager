/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A link to a folder deleted the files of the folder it points to (#97). */
class DocumentLinksTest {
    @Test
    fun onlyALinkIsALink() {
        // lrwxrwxrwx, drwx------ and -rw-------, as MT Manager's provider writes them.
        assertEquals("/storage/emulated/0", DocumentLinks.targetOf("41471|10234|10234|/storage/emulated/0"))
        assertEquals("../a|b", DocumentLinks.targetOf("41471|10234|10234|../a|b"))
        assertNull(DocumentLinks.targetOf("16832|10234|10234"))
        assertNull(DocumentLinks.targetOf("33152|10234|10234"))
    }

    @Test
    fun aLinkWithoutItsTargetIsStillALink() {
        assertEquals("", DocumentLinks.targetOf("41471|10234|10234"))
        assertEquals("", DocumentLinks.targetOf("41471"))
    }

    @Test
    fun whatIsNotUnderstoodIsNoLink() {
        for (extras in listOf(null, "", "|", "a|b|c|d", "0xa1ff|0|0|/x")) assertNull(DocumentLinks.targetOf(extras))
    }

    /** A provider that says nothing about links: the folder goes whole, or else one by one. */
    @Test
    fun aFolderOfAnotherAppIsDeletedWholeFirst() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val job = File(main, "java/me/zhanghai/android/files/filejob/FileJobs.kt").readText()
            .substringAfter("class DeleteFileJob(").substringBefore("\nprivate fun ")
        val before = job.indexOf("if (!directory.mayHideLinks) return FileVisitResult.CONTINUE")
        assertTrue(before in 0 until job.indexOf("directory.delete()"))
        assertTrue(job.contains("FileVisitResult.SKIP_SUBTREE"))
    }
}
