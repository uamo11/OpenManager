/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NativeExtractTest {

    @Test
    fun internalStoragePathsMapToTheRealFolderBelowFuse() {
        assertEquals("/data/media/0/Download/a.zip", RootExtract.toDataMedia("/storage/emulated/0/Download/a.zip"))
        assertEquals("/data/media/10/x", RootExtract.toDataMedia("/storage/emulated/10/x"))
        assertEquals("/data/media/0", RootExtract.toDataMedia("/storage/emulated/0"))
        assertEquals("/data/media/0/DCIM", RootExtract.toDataMedia("/sdcard/DCIM"))
        assertEquals("/data/media/0/a", RootExtract.toDataMedia("/storage/self/primary/a"))
        // SD cards, app data and system paths stay as they are.
        assertNull(RootExtract.toDataMedia("/storage/1234-ABCD/a.zip"))
        assertNull(RootExtract.toDataMedia("/data/local/tmp/a.zip"))
        assertNull(RootExtract.toDataMedia("/storage/emulated/legacy/a"))
        assertNull(RootExtract.toDataMedia("/storage/emulated/0x/a"))
    }

    @Test
    fun theRootScriptQuotesEveryPathAndKeepsThePasswordOutOfArgv() {
        val script = RootExtract.script(
            "/data/app/x/lib/arm64/libomextractbin.so",
            "/data/media/0/Down load/it's.zip",
            "/data/media/0/Down load/it's",
            0,
            ownerLike = "/data/media/0/Down load",
            keepPerms = false,
            password = "p'w \$(reboot)",
            mustExist = listOf("/data/media/0/Down load")
        )
        val lines = script.trim().lines()
        assertEquals("echo \"PID $$\"", lines[0])
        assertTrue(lines[1].startsWith("[ -d '/data/media/0/Down load' ] ||"))
        // Single quotes: no expansion of $(...), and the quote inside is closed and escaped.
        assertEquals("export OM_EXTRACT_PASSWORD='p'\\''w \$(reboot)'", lines[2])
        val exec = lines[3]
        assertTrue(exec.startsWith("exec '/data/app/x/lib/arm64/libomextractbin.so' extract "))
        assertTrue(exec.contains("'/data/media/0/Down load/it'\\''s.zip' '/data/media/0/Down load/it'\\''s'"))
        assertTrue(exec.endsWith("--threads 0 --owner-like '/data/media/0/Down load'"))
        assertFalse(exec.contains("p'w"))
        assertFalse(script.contains("--keep-perms"))
    }

    @Test
    fun systemDestinationsKeepTheArchivePermissions() {
        val script = RootExtract.script("/l", "/data/media/0/a.tar", "/data/local/tmp/a", 2, null, true, null, emptyList())
        assertFalse(script.contains("OM_EXTRACT_PASSWORD"))
        assertFalse(script.contains("--owner-like"))
        assertTrue(script.trim().lines().last().endsWith("--threads 2 --keep-perms"))
    }

    @Test
    fun theLauncherResultLineIsParsed() {
        val ok = NativeExtractor.Result.parseLine("R 0 1 5000 12 3 1048576 2 1 0 0")!!
        assertTrue(ok.isSuccess)
        assertEquals(1, ok.format)
        assertEquals(5000, ok.files)
        assertEquals(12, ok.dirs)
        assertEquals(3, ok.symlinks)
        assertEquals(1048576, ok.bytes)
        assertEquals(2, ok.unsafeSkipped)
        assertEquals(1, ok.conflicts)
        val noSpace = NativeExtractor.Result.parseLine("R 3 1 0 0 0 0 0 0 900 100")!!
        assertEquals(NativeExtractor.CODE_NO_SPACE, noSpace.code)
        assertEquals(900, noSpace.need)
        assertEquals(100, noSpace.free)
        assertFalse(noSpace.shouldFallBack)
        assertNull(NativeExtractor.Result.parseLine("P 1 2 3 4"))
        assertNull(NativeExtractor.Result.parseLine("R 0 1"))
    }

    @Test
    fun formatsAndPasswordsTheNativeEngineCannotDoGoToTheClassicExtractor() {
        for (code in listOf(
            NativeExtractor.CODE_UNSUPPORTED, NativeExtractor.CODE_PASSWORD_REQUIRED,
            NativeExtractor.CODE_WRONG_PASSWORD, NativeExtractor.CODE_DEST_EXISTS, NativeExtractor.CODE_INTERNAL
        )) {
            assertTrue("code $code", NativeExtractor.Result(longArrayOf(code.toLong())).shouldFallBack)
        }
        for (code in listOf(
            NativeExtractor.CODE_OK, NativeExtractor.CODE_CANCELLED, NativeExtractor.CODE_NO_SPACE,
            NativeExtractor.CODE_CORRUPT, NativeExtractor.CODE_IO
        )) {
            assertFalse("code $code", NativeExtractor.Result(longArrayOf(code.toLong())).shouldFallBack)
        }
    }

    @Test
    fun theSystemPickerListsOpenManagerAsAnAppWhenPickingAFile() {
        val res = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        val provider = File(res, "me/zhanghai/android/files/provider/saf/StorageDocumentsProvider.kt").readText()
        // FLAG_EMPTY = 1 << 16: DocumentsUI hides the root in GET_CONTENT/OPEN only (the app item
        // then opens OpenManager), and keeps it for saving and for picking a folder.
        assertTrue(provider.contains("FLAG_EMPTY = 1 shl 16"))
        assertTrue(Regex("Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD[\\s\\S]*or FLAG_EMPTY").containsMatchIn(provider))
    }
}
