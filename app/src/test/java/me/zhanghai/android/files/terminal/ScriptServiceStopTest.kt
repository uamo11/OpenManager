/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ScriptServiceStopTest {
    /** Stopped with a new session on its way, Android closes the app (#96). */
    @Test
    fun theServiceOnlyStopsIfNothingElseWasAsked() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val source = File(main, "java/me/zhanghai/android/files/terminal/ScriptExecutionService.kt").readText()
        assertTrue(source.contains("this.startId = startId"))
        assertEquals(listOf("stopSelf(startId)"), Regex("stopSelf\\([^)]*\\)").findAll(source).map { it.value }.toList())
    }
}
