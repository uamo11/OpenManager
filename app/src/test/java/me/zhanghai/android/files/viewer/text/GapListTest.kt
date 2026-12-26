/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import io.github.rosemoe.sora.widget.EditorRenderer
import io.github.rosemoe.sora.widget.layout.WordwrapLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GapListTest {
    @Test
    fun behavesAsAnArrayList() {
        val random = Random(20261226)
        val expected = ArrayList<Int>()
        val list = GapList<Int>()
        repeat(20_000) { step ->
            when (random.nextInt(if (expected.size > 400) 5 else 4)) {
                0 -> random.nextInt(expected.size + 1).let { expected.add(it, step); list.add(it, step) }
                1 -> {
                    val at = random.nextInt(expected.size + 1)
                    val some = List(random.nextInt(40)) { step * 100 + it }
                    assertEquals(expected.addAll(at, some), list.addAll(at, some))
                }
                2 -> if (expected.isNotEmpty()) {
                    random.nextInt(expected.size).let { assertEquals(expected.set(it, step), list.set(it, step)) }
                }
                else -> repeat(minOf(expected.size, 15)) {
                    val at = random.nextInt(expected.size)
                    assertEquals(expected.removeAt(at), list.removeAt(at))
                }
            }
            assertEquals(expected.size, list.size)
        }
        assertEquals(expected, list.toList())
        list.clear()
        assertTrue(list.isEmpty())
        list.addAll(expected)
        assertEquals(expected, list)
        assertEquals(expected, GapList(expected))
    }

    /** What the editor does on every key press in a wrapped line of 80 000 rows. */
    @Test
    fun replacingTheRowsOfAHugeLineIsLinear() {
        val rows = 80_000
        val list = GapList((0 until rows).toList())
        val start = System.nanoTime()
        repeat(20) {
            repeat(rows - 10) { list.removeAt(5) }
            assertEquals(10, list.size)
            list.addAll(5, (0 until rows - 10).toList())
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        // In an ArrayList these are 20 × 80 000² / 2 moves: more than a minute.
        assertTrue("took $ms ms", ms < 5_000)
        assertEquals(rows, list.size)
    }

    /** [OmCodeEditor] replaces these by reflection: a new version of the library may rename them. */
    @Test
    fun theEditorLibraryStillHasTheReplacedFields() {
        assertEquals(
            io.github.rosemoe.sora.graphics.Paint::class.java,
            EditorRenderer::class.java.getDeclaredField("paintGeneral").type
        )
        assertEquals(List::class.java, WordwrapLayout::class.java.getDeclaredField("rowTable").type)
    }
}
