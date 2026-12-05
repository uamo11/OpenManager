/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Test

/** The compare screen's change map: the ends of the strip are the ends of the file. */
class DiffOverviewSeekTest {

    @Test
    fun theEndsOfTheStripAreTheEndsOfTheFile() {
        // Finger near the top with a stale visible count of 1: line 0, not a few lines down.
        assertEquals(0, DiffOverviewView.seekTarget(10f, 1900, 300, 1))
        assertEquals(0, DiffOverviewView.seekTarget(10f, 1900, 300, 20))
        assertEquals(299, DiffOverviewView.seekTarget(1890f, 1900, 300, 20))
        // In between, the thumb's middle sits under the finger.
        assertEquals(140, DiffOverviewView.seekTarget(950f, 1900, 300, 20))
        assertEquals(0, DiffOverviewView.seekTarget(500f, 1900, 0, 20))
    }
}
