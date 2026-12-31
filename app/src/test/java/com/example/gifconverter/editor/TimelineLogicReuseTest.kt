package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** onDraw 零分配复用版与原分配版结果一致（阶段5 S2）。 */
class TimelineLogicReuseTest {

    @Test
    fun compositionToSegmentIntoMatchesAllocatingVersion() {
        val prefix = segmentPrefixSums(
            listOf(SegmentSpan(0, 1000), SegmentSpan(2000, 3500), SegmentSpan(5000, 6000))
        )
        val out = SegmentLookup()
        for (ms in listOf(-100L, 0L, 500L, 1000L, 2499L, 2500L, 9999L)) {
            val expected = compositionToSegment(prefix, ms)
            assertTrue(compositionToSegmentInto(prefix, ms, out))
            assertEquals(expected!!.first, out.index)
            assertEquals(expected.second, out.offsetMs)
        }
    }

    @Test
    fun compositionToSegmentIntoEmptyReturnsFalse() {
        assertFalse(compositionToSegmentInto(LongArray(1), 0L, SegmentLookup()))
    }

    @Test
    fun aspectFillIntoMatchesAllocatingVersion() {
        val out = AspectFillSrcRectHolder()
        val cases = listOf(
            intArrayOf(1920, 1080), intArrayOf(1080, 1920),
            intArrayOf(100, 100), intArrayOf(0, 100)
        )
        for ((w, h) in cases) {
            val expected = aspectFillSourceRect(w, h, slotWidth = 90f, slotHeight = 160f)
            aspectFillSourceRectInto(w, h, slotWidth = 90f, slotHeight = 160f, out)
            assertEquals(expected.left, out.left)
            assertEquals(expected.top, out.top)
            assertEquals(expected.right, out.right)
            assertEquals(expected.bottom, out.bottom)
        }
    }

    @Test
    fun holdersAreReusedAcrossCalls() {
        val lookup = SegmentLookup()
        val prefix = segmentPrefixSums(listOf(SegmentSpan(0, 1000)))
        compositionToSegmentInto(prefix, 10L, lookup)
        val firstIndex = lookup.index
        compositionToSegmentInto(prefix, 20L, lookup)
        assertEquals(firstIndex, lookup.index)
        assertEquals(20L, lookup.offsetMs)
        assertSame(lookup, lookup)
    }
}
