/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.sqlite

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SqliteWorkingCopyTest {

    private fun database(writeVersion: Int, readVersion: Int): File {
        val bytes = ByteArray(4096)
        "SQLite format 3\u0000".toByteArray().copyInto(bytes)
        bytes[18] = writeVersion.toByte()
        bytes[19] = readVersion.toByte()
        return File.createTempFile("om_sqlite", ".db").apply {
            deleteOnExit()
            writeBytes(bytes)
        }
    }

    @Test
    fun journalModeHeaderIsPutBack() {
        val wal = database(2, 2)
        val header = SqliteWorkingCopy.readJournalHeader(wal)
        assertArrayEquals(byteArrayOf(2, 2), header)

        // Android opened the copy in rollback mode; saving gives the WAL mode back.
        val copy = database(1, 1)
        SqliteWorkingCopy.writeJournalHeader(copy, header)
        assertArrayEquals(byteArrayOf(2, 2), SqliteWorkingCopy.readJournalHeader(copy))
        assertEquals(4096L, copy.length())

        // Anything that is not a journal mode is left alone.
        SqliteWorkingCopy.writeJournalHeader(copy, byteArrayOf(7, 7))
        assertArrayEquals(byteArrayOf(2, 2), SqliteWorkingCopy.readJournalHeader(copy))

        val tiny = File.createTempFile("om_sqlite", ".db").apply { deleteOnExit(); writeBytes(ByteArray(10)) }
        assertNull(SqliteWorkingCopy.readJournalHeader(tiny))
    }

    @Test
    fun appDatabasesAreRwRw() {
        assertEquals("660", Integer.toOctalString(SqliteWorkingCopy.APP_DATABASE_MODE))
        assertEquals(listOf("-wal", "-shm", "-journal"), SqliteWorkingCopy.SIDECARS)
    }
}
