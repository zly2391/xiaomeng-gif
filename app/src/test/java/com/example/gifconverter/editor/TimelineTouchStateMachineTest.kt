package com.example.gifconverter.editor

import com.example.gifconverter.editor.TimelineTouchStateMachine.Intent
import com.example.gifconverter.editor.TimelineTouchStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTouchStateMachineTest {

    private fun machine(): TimelineTouchStateMachine =
        TimelineTouchStateMachine(longPressSlopPx = 10f, dragMovedThresholdPx = 3f).apply {
            compositionDurationMs = 10_000L
            setPositionMs(5_000f)
            setPixelsPerMs(0.1f)
        }

    @Test
    fun downOnSegmentSchedulesLongPressOnly() {
        val m = machine()
        val intents = m.onDown(100f, 50f, hitSegmentId = 7L, withinWidth = true)
        assertEquals(listOf(Intent.ScheduleLongPress), intents)
        assertEquals(State.PENDING_SEGMENT, m.state)
        assertFalse(m.isDragging)
    }

    @Test
    fun downOnEmptyStartsDrag() {
        val m = machine()
        val intents = m.onDown(100f, 50f, hitSegmentId = null, withinWidth = true)
        assertTrue(Intent.DragStart in intents)
        assertTrue(m.isDragging)
    }

    @Test
    fun downOutsideWidthNotConsumed() {
        val m = machine()
        assertTrue(m.onDown(-5f, 50f, hitSegmentId = null, withinWidth = false).isEmpty())
        assertEquals(State.IDLE, m.state)
    }

    @Test
    fun singleFingerDragScrollsAndDedupsSameMs() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        // 左移 100px / 0.1px每毫秒 = 位置 +1000ms
        val first = m.onMove(400f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.ScrollTo(6_000f) in first)
        assertTrue(m.draggingMoved)
        // 同位置再移动：毫秒未变不重复上报
        val second = m.onMove(400f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertFalse(second.any { it is Intent.ScrollTo })
        val up = m.onUp(400f, viewWidthPx = 1_000f)
        assertTrue(Intent.DragEnd in up)
        assertFalse(up.any { it is Intent.EmptyTap })
        assertEquals(State.IDLE, m.state)
    }

    @Test
    fun dragClampsToCompositionBounds() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        val intents = m.onMove(-10_000f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.ScrollTo(10_000f) in intents)
        assertEquals(10_000f, m.currentPositionMs, 0.001f)
    }

    @Test
    fun dragAppliesSnapper() {
        val m = machine()
        m.snapper = { if (it in 5_900L..6_100L) 6_000L else it }
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        // 原始目标 6050ms，吸附到片段边界 6000
        val intents = m.onMove(395f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.ScrollTo(6_000f) in intents)
    }

    @Test
    fun emptyTapSeeksAndReportsEmptyTap() {
        val m = machine()
        m.onDown(600f, 50f, hitSegmentId = null, withinWidth = true)
        val up = m.onUp(600f, viewWidthPx = 1_000f)
        // 点击点在中心右侧 100px => +1000ms
        assertTrue(Intent.ScrollTo(6_000f) in up)
        assertTrue(Intent.EmptyTap(6_000f) in up)
        assertTrue(Intent.DragEnd in up)
    }

    @Test
    fun segmentTapSeeksAndSelects() {
        val m = machine()
        m.onDown(600f, 50f, hitSegmentId = 7L, withinWidth = true)
        val up = m.onUp(600f, viewWidthPx = 1_000f)
        assertTrue(Intent.CancelLongPress in up)
        assertTrue(Intent.ScrollTo(6_000f) in up)
        assertTrue(Intent.SegmentTap(7L) in up)
        assertFalse(Intent.DragEnd in up)
    }

    @Test
    fun longPressFiresSelectsAndUpDoesNotTap() {
        val m = machine()
        m.onDown(600f, 50f, hitSegmentId = 7L, withinWidth = true)
        val fired = m.onLongPressFired()
        assertTrue(Intent.LongPressSegment(7L) in fired)
        assertEquals(State.LONG_PRESSED, m.state)
        val up = m.onUp(600f, viewWidthPx = 1_000f)
        assertFalse(up.any { it is Intent.SegmentTap })
        assertFalse(up.any { it is Intent.ScrollTo })
        assertEquals(5_000f, m.currentPositionMs, 0.001f)
    }

    @Test
    fun moveBeyondSlopBeforeLongPressConvertsToDrag() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = 7L, withinWidth = true)
        val intents = m.onMove(480f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.CancelLongPress in intents)
        assertTrue(Intent.DragStart in intents)
        assertTrue(m.isDragging)
        // 长按计时随后到期不得再触发选中
        assertTrue(m.onLongPressFired().isEmpty())
    }

    @Test
    fun longPressThenMoveBeyondSlopConvertsToDrag() {
        // 修复：长按已触发后手指不再被锁死，移动超 slop 转拖动
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = 7L, withinWidth = true)
        m.onLongPressFired()
        val convert = m.onMove(480f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.DragStart in convert)
        assertTrue(m.isDragging)
        // 转换锚点 480，左移至 380 => +1000ms，不跳位
        val drag = m.onMove(380f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.ScrollTo(6_000f) in drag)
        val up = m.onUp(380f, viewWidthPx = 1_000f)
        assertTrue(Intent.DragEnd in up)
        assertFalse(up.any { it is Intent.SegmentTap })
    }

    @Test
    fun secondFingerWhilePendingDoesNotEndDrag() {
        // 修复：长按待定时第二指落下不再无条件 onDraggingEnd
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = 7L, withinWidth = true)
        val intents = m.onPointerDown(pointerCount = 2, distancePx = 200f)
        assertTrue(Intent.CancelLongPress in intents)
        assertFalse(Intent.DragEnd in intents)
        assertTrue(m.isPinching)
    }

    @Test
    fun secondFingerWhileLongPressedDoesNotEndDrag() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = 7L, withinWidth = true)
        m.onLongPressFired()
        val intents = m.onPointerDown(pointerCount = 2, distancePx = 200f)
        assertFalse(Intent.DragEnd in intents)
        assertTrue(m.isPinching)
    }

    @Test
    fun secondFingerWhileDraggingEndsDragOnce() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onMove(450f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        val intents = m.onPointerDown(pointerCount = 2, distancePx = 200f)
        assertEquals(1, intents.count { it == Intent.DragEnd })
        assertTrue(m.isPinching)
        assertFalse(m.isDragging)
    }

    @Test
    fun pinchScalesPixelsPerMsAndClamps() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onPointerDown(pointerCount = 2, distancePx = 100f)
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 200f)
        assertEquals(0.2f, m.pixelsPerMs, 0.0001f)
        // 指距 0（双指重合）保持缩放不污染
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 0f)
        assertEquals(0.2f, m.pixelsPerMs, 0.0001f)
        // 极端放大钳制到上限
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 100_000f)
        assertEquals(
            TimelineTouchStateMachine.MAX_PIXELS_PER_MS, m.pixelsPerMs, 0.0001f
        )
    }

    @Test
    fun pinchReleaseOneFingerContinuesDragWithoutJump() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onPointerDown(pointerCount = 2, distancePx = 100f)
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 100f)
        val up = m.onPointerUp(pointerCountBeforeUp = 2, remainingX = 300f)
        assertTrue(Intent.PinchEnded in up)
        assertTrue(Intent.DragStart in up)
        assertTrue(m.isDragging)
        assertTrue(m.draggingMoved)
        // 剩余手指在 300 处重锚，左移 50px / 0.1 = +500ms
        val drag = m.onMove(250f, 50f, pointerCount = 1, pinchDistancePx = 0f)
        assertTrue(Intent.ScrollTo(5_500f) in drag)
        // 接续拖动松手不误判轻点
        val end = m.onUp(250f, viewWidthPx = 1_000f)
        assertFalse(end.any { it is Intent.EmptyTap })
        assertTrue(Intent.DragEnd in end)
    }

    @Test
    fun thirdFingerUpKeepsPinchingAndReanchors() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onPointerDown(pointerCount = 2, distancePx = 100f)
        val intents = m.onPointerUp(pointerCountBeforeUp = 3, remainingX = null)
        assertTrue(intents.isEmpty())
        assertTrue(m.isPinching)
        // 指距基准已作废：下个 MOVE 只重锚不缩放
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 300f)
        assertEquals(0.1f, m.pixelsPerMs, 0.0001f)
        m.onMove(500f, 50f, pointerCount = 2, pinchDistancePx = 600f)
        assertEquals(0.2f, m.pixelsPerMs, 0.0001f)
    }

    @Test
    fun cancelWhileDraggingEndsWithoutTapSeek() {
        // 修复：CANCEL 不再轻点定位
        val m = machine()
        m.onDown(600f, 50f, hitSegmentId = null, withinWidth = true)
        val intents = m.onCancel()
        assertTrue(Intent.DragEnd in intents)
        assertFalse(intents.any { it is Intent.ScrollTo })
        assertFalse(intents.any { it is Intent.EmptyTap })
        assertEquals(5_000f, m.currentPositionMs, 0.001f)
        assertEquals(State.IDLE, m.state)
    }

    @Test
    fun cancelWhilePendingSegmentDoesNotSelect() {
        val m = machine()
        m.onDown(600f, 50f, hitSegmentId = 7L, withinWidth = true)
        val intents = m.onCancel()
        assertTrue(Intent.CancelLongPress in intents)
        assertFalse(intents.any { it is Intent.SegmentTap })
        assertFalse(intents.any { it is Intent.ScrollTo })
        assertEquals(State.IDLE, m.state)
    }

    @Test
    fun cancelWhilePinchingEndsPinch() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onPointerDown(pointerCount = 2, distancePx = 100f)
        val intents = m.onCancel()
        assertTrue(Intent.PinchEnded in intents)
        assertEquals(State.IDLE, m.state)
        assertFalse(m.isPinching)
    }

    @Test
    fun upWhilePinchingEndsPinch() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = null, withinWidth = true)
        m.onPointerDown(pointerCount = 2, distancePx = 100f)
        val intents = m.onUp(500f, viewWidthPx = 1_000f)
        assertTrue(Intent.PinchEnded in intents)
        assertEquals(State.IDLE, m.state)
    }

    @Test
    fun setPixelsPerMsClampsAndRejectsInvalid() {
        val m = machine()
        assertTrue(m.setPixelsPerMs(100f))
        assertEquals(TimelineTouchStateMachine.MAX_PIXELS_PER_MS, m.pixelsPerMs, 0.0001f)
        assertFalse(m.setPixelsPerMs(Float.NaN))
        assertFalse(m.setPixelsPerMs(0f))
        assertEquals(TimelineTouchStateMachine.MAX_PIXELS_PER_MS, m.pixelsPerMs, 0.0001f)
    }

    @Test
    fun resetSilentlyClearsGesture() {
        val m = machine()
        m.onDown(500f, 50f, hitSegmentId = 7L, withinWidth = true)
        m.reset()
        assertEquals(State.IDLE, m.state)
        assertTrue(m.onLongPressFired().isEmpty())
    }
}
