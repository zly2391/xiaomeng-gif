package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubbingStateTest {

    @Test
    fun startFinishRestoresPlayingState() {
        val session = ScrubSession()
        assertTrue(session.start(wasPlaying = true))
        assertTrue(session.isActive)
        assertTrue(session.finish())
        assertFalse(session.isActive)
    }

    @Test
    fun pausedBeforeDragStaysPaused() {
        val session = ScrubSession()
        assertTrue(session.start(wasPlaying = false))
        assertFalse(session.finish())
    }

    @Test
    fun repeatedStartDoesNotOverwritePlayingState() {
        val session = ScrubSession()
        assertTrue(session.start(wasPlaying = true))
        // 双指缩放等路径可能重复回调 onDraggingStart，不得覆盖拖动前状态
        assertFalse(session.start(wasPlaying = false))
        assertTrue(session.finish())
    }

    @Test
    fun finishWithoutStartIsNoOp() {
        val session = ScrubSession()
        assertFalse(session.finish())
        assertFalse(session.isActive)
    }

    @Test
    fun recordSeekCountsOnlyWhileActive() {
        val session = ScrubSession()
        assertFalse(session.recordSeek())
        assertEquals(0, session.seekCount)
        session.start(wasPlaying = false)
        assertTrue(session.recordSeek())
        assertTrue(session.recordSeek())
        assertEquals(2, session.seekCount)
        session.finish()
        assertFalse(session.recordSeek())
        assertEquals(2, session.seekCount)
    }

    @Test
    fun cancelClearsSessionWithoutResume() {
        val session = ScrubSession()
        session.start(wasPlaying = true)
        session.cancel()
        assertFalse(session.isActive)
        assertFalse(session.finish())
        // 取消后可重新开始新会话
        assertTrue(session.start(wasPlaying = false))
        assertEquals(0, session.seekCount)
    }

    @Test
    fun toleranceMatchesOfficialWidthFormulaWhenFitToWidth() {
        // scrubber 400dp 宽映射 10 秒：pixelsPerMs = 400dp*density/10000ms
        // density=2 时宽度 800px，pixelsPerMs=0.08，2dp=4px → 50ms → 0.005
        val fraction = scrubbingFractionalTolerance(
            toleranceDp = 2.0,
            density = 2f,
            pixelsPerMs = 0.08f,
            compositionDurationMs = 10_000L
        )
        assertEquals(0.005, fraction!!, 1e-9)
    }

    @Test
    fun toleranceShrinksWhenZoomedIn() {
        val zoomedOut = scrubbingFractionalTolerance(2.0, 2f, 0.08f, 10_000L)!!
        val zoomedIn = scrubbingFractionalTolerance(2.0, 2f, 0.8f, 10_000L)!!
        assertTrue(zoomedIn < zoomedOut)
        assertEquals(zoomedOut / 10.0, zoomedIn, 1e-9)
    }

    @Test
    fun toleranceClampedToMaximum() {
        // 极短片 + 极小缩放：原始比例远超上限，必须钳制
        val fraction = scrubbingFractionalTolerance(
            toleranceDp = 2.0,
            density = 3f,
            pixelsPerMs = 0.001f,
            compositionDurationMs = 500L
        )
        assertEquals(MAX_SCRUBBING_TOLERANCE_FRACTION, fraction!!, 0.0)
    }

    @Test
    fun toleranceNullOnInvalidInput() {
        assertNull(scrubbingFractionalTolerance(0.0, 2f, 0.1f, 10_000L))
        assertNull(scrubbingFractionalTolerance(2.0, 0f, 0.1f, 10_000L))
        assertNull(scrubbingFractionalTolerance(2.0, 2f, 0f, 10_000L))
        assertNull(scrubbingFractionalTolerance(2.0, 2f, 0.1f, 0L))
        assertNull(scrubbingFractionalTolerance(2.0, 2f, Float.NaN, 10_000L))
    }
}
