/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

/**
 * A list with its free space where the last change was made (a gap buffer), so that many
 * insertions and removals in the same place cost O(1) each instead of moving the rest of the list.
 *
 * The editor keeps one entry per visual row of a wrapped text and, on every key press, removes the
 * rows of the edited line one by one: O(rows²) moves in an ArrayList, which for a line of a million
 * characters (25 000 rows) took longer than typing.
 */
class GapList<E>(initial: Collection<E> = emptyList()) : AbstractMutableList<E>(), RandomAccess {
    private var items = arrayOfNulls<Any?>(maxOf(MIN_CAPACITY, initial.size))
    private var gapStart = 0
    private var gapEnd = items.size

    init {
        if (initial.isNotEmpty()) addAll(initial)
    }

    override val size: Int
        get() = items.size - (gapEnd - gapStart)

    private fun physical(index: Int): Int = if (index < gapStart) index else index + (gapEnd - gapStart)

    private fun checkIndex(index: Int, limit: Int) {
        if (index < 0 || index >= limit) throw IndexOutOfBoundsException("index $index, size $size")
    }

    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): E {
        checkIndex(index, size)
        return items[physical(index)] as E
    }

    @Suppress("UNCHECKED_CAST")
    override fun set(index: Int, element: E): E {
        checkIndex(index, size)
        val at = physical(index)
        val old = items[at] as E
        items[at] = element
        return old
    }

    override fun add(index: Int, element: E) {
        checkIndex(index, size + 1)
        makeRoom(1)
        moveGapTo(index)
        items[gapStart++] = element
        modCount++
    }

    override fun addAll(index: Int, elements: Collection<E>): Boolean {
        checkIndex(index, size + 1)
        if (elements.isEmpty()) return false
        makeRoom(elements.size)
        moveGapTo(index)
        for (element in elements) items[gapStart++] = element
        modCount++
        return true
    }

    override fun addAll(elements: Collection<E>): Boolean = addAll(size, elements)

    @Suppress("UNCHECKED_CAST")
    override fun removeAt(index: Int): E {
        checkIndex(index, size)
        moveGapTo(index)
        val old = items[gapEnd] as E
        items[gapEnd++] = null
        modCount++
        return old
    }

    override fun clear() {
        items = arrayOfNulls(MIN_CAPACITY)
        gapStart = 0
        gapEnd = items.size
        modCount++
    }

    private fun moveGapTo(index: Int) {
        if (index == gapStart) return
        val gap = gapEnd - gapStart
        if (index < gapStart) {
            System.arraycopy(items, index, items, index + gap, gapStart - index)
            // What was left behind must not keep objects alive.
            java.util.Arrays.fill(items, index, minOf(index + gap, gapStart), null)
        } else {
            System.arraycopy(items, gapEnd, items, gapStart, index - gapStart)
            java.util.Arrays.fill(items, maxOf(gapEnd, index), index + gap, null)
        }
        gapStart = index
        gapEnd = index + gap
    }

    private fun makeRoom(count: Int) {
        if (gapEnd - gapStart >= count) return
        val size = size
        val capacity = maxOf(size + count, size + (size shr 1), MIN_CAPACITY)
        val grown = arrayOfNulls<Any?>(capacity)
        System.arraycopy(items, 0, grown, 0, gapStart)
        val tail = items.size - gapEnd
        System.arraycopy(items, gapEnd, grown, capacity - tail, tail)
        items = grown
        gapEnd = capacity - tail
    }

    private companion object {
        const val MIN_CAPACITY = 16
    }
}
