package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeRangeTest {

    @Test
    fun durationIsEndMinusStart() {
        assertEquals(4_000L, TimeRange(1_000L, 5_000L).duration)
        assertEquals(0L, TimeRange(5_000L, 5_000L).duration)
    }

    @Test
    fun isValidRequiresNonNegativeStartAndEndAfterStart() {
        assertTrue(TimeRange(0L, 1L).isValid())
        assertFalse(TimeRange(5_000L, 5_000L).isValid())
        assertFalse(TimeRange(6_000L, 5_000L).isValid())
        assertFalse(TimeRange(-1L, 5_000L).isValid())
    }

    @Test
    fun containsIncludesBothEnds() {
        val range = TimeRange(1_000L, 5_000L)
        assertTrue(range.contains(1_000L))
        assertTrue(range.contains(3_000L))
        assertTrue(range.contains(5_000L))
        assertFalse(range.contains(999L))
        assertFalse(range.contains(5_001L))
    }

    @Test
    fun intersectsExcludesTouchingRanges() {
        val range = TimeRange(0L, 10_000L)
        assertTrue(range.intersects(TimeRange(5_000L, 15_000L)))
        assertTrue(range.intersects(TimeRange(2_000L, 3_000L)))
        assertFalse(range.intersects(TimeRange(10_000L, 20_000L)))
        assertFalse(range.intersects(TimeRange(20_000L, 30_000L)))
    }

    @Test
    fun copyIsIndependent() {
        val range = TimeRange(1_000L, 5_000L)
        val copy = range.copy()
        copy.start = 2_000L
        assertEquals(1_000L, range.start)
        assertEquals(2_000L, copy.start)
    }

    @Test
    fun videoSegmentDurationAndUniqueIds() {
        val a = VideoSegment.create(1_000L, 4_500L)
        val b = VideoSegment.create(4_500L, 9_000L)
        assertEquals(3_500L, a.duration)
        assertEquals(4_500L, b.duration)
        assertNotEquals(a.id, b.id)
    }
}
