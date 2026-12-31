package com.example.gifconverter.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CropTouchStateMachineTest {

    // 触摸区 24、最小框 40（与 View 的 24dp/40dp 在 density=1 时同值）
    private fun machine() = CropTouchStateMachine(
        cornerTouchAreaPx = 24f,
        minCropSizePx = 40f
    )

    private fun crop() = CropBounds(100f, 100f, 500f, 400f)
    private fun display() = CropBounds(0f, 0f, 1000f, 800f)

    private fun assertBounds(
        expected: CropBounds, actual: CropBounds?
    ) {
        assertTrue(actual != null)
        assertEquals(expected.left, actual!!.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    @Test
    fun hitTestCorners() {
        val m = machine()
        val c = crop()
        assertEquals(CropTouchMode.RESIZE_TOP_LEFT, m.hitTest(105f, 105f, c))
        assertEquals(CropTouchMode.RESIZE_TOP_RIGHT, m.hitTest(495f, 105f, c))
        assertEquals(CropTouchMode.RESIZE_BOTTOM_LEFT, m.hitTest(105f, 395f, c))
        assertEquals(CropTouchMode.RESIZE_BOTTOM_RIGHT, m.hitTest(495f, 395f, c))
    }

    @Test
    fun hitTestEdges() {
        val m = machine()
        val c = crop()
        assertEquals(CropTouchMode.RESIZE_TOP, m.hitTest(300f, 105f, c))
        assertEquals(CropTouchMode.RESIZE_BOTTOM, m.hitTest(300f, 395f, c))
        assertEquals(CropTouchMode.RESIZE_LEFT, m.hitTest(105f, 250f, c))
        assertEquals(CropTouchMode.RESIZE_RIGHT, m.hitTest(495f, 250f, c))
    }

    @Test
    fun hitTestInsideDragAndOutsideNone() {
        val m = machine()
        val c = crop()
        assertEquals(CropTouchMode.DRAG, m.hitTest(300f, 250f, c))
        assertEquals(CropTouchMode.NONE, m.hitTest(50f, 50f, c))
        // 边投影落在线段外不误触发 resize
        assertEquals(CropTouchMode.NONE, m.hitTest(700f, 105f, c))
        assertEquals(CropTouchMode.NONE, m.hitTest(105f, 700f, c))
    }

    @Test
    fun hitTestSmallCropPrefersDrag() {
        val m = machine()
        val small = CropBounds(100f, 100f, 140f, 140f)
        assertEquals(CropTouchMode.DRAG, m.hitTest(120f, 120f, small))
        // 贴近角点（半个触摸区内）才缩放
        assertEquals(CropTouchMode.RESIZE_TOP_LEFT, m.hitTest(102f, 102f, small))
        assertEquals(CropTouchMode.RESIZE_BOTTOM_RIGHT, m.hitTest(138f, 138f, small))
    }

    @Test
    fun downOutsideNotConsumed() {
        val m = machine()
        assertFalse(m.onDown(0, 50f, 50f, crop()))
        assertFalse(m.isActive)
        assertEquals(CropTouchStateMachine.INVALID_POINTER_ID, m.activePointerId)
    }

    @Test
    fun dragMovesWholeCropAndClampsToDisplay() {
        val m = machine()
        assertTrue(m.onDown(0, 300f, 250f, crop()))
        assertBounds(
            CropBounds(150f, 130f, 550f, 430f),
            m.onMove(350f, 280f, display(), ratio = 0f, fixedRatio = false)
        )
        // 拖出显示区域钳制贴边，尺寸不变
        assertBounds(
            CropBounds(600f, 500f, 1000f, 800f),
            m.onMove(5000f, 5000f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun resizeBottomRightFree() {
        val m = machine()
        m.onDown(0, 495f, 395f, crop())
        assertBounds(
            CropBounds(100f, 100f, 600f, 450f),
            m.onMove(595f, 445f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun resizeTopLeftFreeKeepsMinSize() {
        val m = machine()
        m.onDown(0, 105f, 105f, crop())
        // 左上拖过右下：钳制到最小框 40
        assertBounds(
            CropBounds(460f, 360f, 500f, 400f),
            m.onMove(900f, 900f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun resizeEdgesFree() {
        val m = machine()
        m.onDown(0, 300f, 105f, crop())
        assertBounds(
            CropBounds(100f, 145f, 500f, 400f),
            m.onMove(300f, 150f, display(), ratio = 0f, fixedRatio = false)
        )
        val m2 = machine()
        m2.onDown(0, 495f, 250f, crop())
        assertBounds(
            CropBounds(100f, 100f, 450f, 400f),
            m2.onMove(445f, 250f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun resizeCornerFixedRatioKeepsRatioAndAnchor() {
        val m = machine()
        // 1:1，右下角向外拖：宽高同步，左上锚点不动
        m.onDown(0, 395f, 395f, CropBounds(100f, 100f, 400f, 400f))
        val result = m.onMove(495f, 445f, display(), ratio = 1f, fixedRatio = true)
        assertBounds(CropBounds(100f, 100f, 500f, 500f), result)
    }

    @Test
    fun resizeCornerFixedRatioShrinksAtDisplayEdge() {
        val m = machine()
        // 16:9 左上角向左上拖出界：贴边整体缩小不破比例，右下锚点不动
        m.onDown(0, 405f, 305f, CropBounds(400f, 300f, 880f, 570f))
        val result = m.onMove(-500f, -500f, display(), ratio = 16f / 9f, fixedRatio = true)
        assertTrue(result != null)
        assertEquals(880f, result!!.right, 0.001f)
        assertEquals(570f, result.bottom, 0.001f)
        assertEquals(16f / 9f, result.width() / result.height(), 0.001f)
        assertTrue(result.left >= 0f && result.top >= 0f)
    }

    @Test
    fun resizeEdgeFixedRatioCenters() {
        val m = machine()
        // 1:1 拖底边：高度定宽度，水平居中
        m.onDown(0, 300f, 495f, CropBounds(100f, 100f, 500f, 500f))
        val result = m.onMove(300f, 395f, display(), ratio = 1f, fixedRatio = true)
        assertBounds(CropBounds(150f, 100f, 450f, 400f), result)
    }

    @Test
    fun secondFingerDownDoesNotStealActivePointer() {
        val m = machine()
        m.onDown(0, 300f, 250f, crop())
        assertTrue(m.onPointerDown())
        assertEquals(0, m.activePointerId)
        assertEquals(CropTouchMode.DRAG, m.mode)
    }

    @Test
    fun activePointerUpRemainingFingerContinuesWithoutJump() {
        // 修复：第一指抬起第二指接续，以当前框+其坐标重锚不跳变
        val m = machine()
        m.onDown(0, 300f, 250f, crop())
        val moved = m.onMove(350f, 280f, display(), ratio = 0f, fixedRatio = false)!!
        val current = CropBounds(moved.left, moved.top, moved.right, moved.bottom)
        // 第二指在 (700,600)，第一指抬起
        assertTrue(
            m.onPointerUp(
                upPointerId = 0,
                remaining = listOf(Triple(1, 700f, 600f)),
                currentCrop = current
            )
        )
        assertEquals(1, m.activePointerId)
        // 接续手指未移动时框保持原样（旧写法坐标突变整框跳走）
        assertBounds(
            current,
            m.onMove(700f, 600f, display(), ratio = 0f, fixedRatio = false)
        )
        // 接续手指移动 20px，框只移动 20px
        assertBounds(
            CropBounds(170f, 130f, 570f, 430f),
            m.onMove(720f, 600f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun nonActivePointerUpIgnored() {
        val m = machine()
        m.onDown(0, 300f, 250f, crop())
        assertTrue(
            m.onPointerUp(
                upPointerId = 1,
                remaining = listOf(Triple(0, 300f, 250f)),
                currentCrop = crop()
            )
        )
        assertEquals(0, m.activePointerId)
        assertBounds(
            CropBounds(150f, 130f, 550f, 430f),
            m.onMove(350f, 280f, display(), ratio = 0f, fixedRatio = false)
        )
    }

    @Test
    fun pointerUpNoRemainingEndsGesture() {
        val m = machine()
        m.onDown(0, 300f, 250f, crop())
        assertFalse(m.onPointerUp(0, emptyList(), crop()))
        assertFalse(m.isActive)
        assertNull(m.onMove(350f, 280f, display(), ratio = 0f, fixedRatio = false))
    }

    @Test
    fun upOrCancelResets() {
        val m = machine()
        m.onDown(0, 495f, 395f, crop())
        assertTrue(m.onUpOrCancel())
        assertFalse(m.isActive)
        assertEquals(CropTouchStateMachine.INVALID_POINTER_ID, m.activePointerId)
        assertFalse(m.onUpOrCancel())
    }

    @Test
    fun resizeModeSurvivesPointerSwitch() {
        val m = machine()
        m.onDown(0, 495f, 395f, crop())
        val moved = m.onMove(545f, 445f, display(), ratio = 0f, fixedRatio = false)!!
        val current = CropBounds(moved.left, moved.top, moved.right, moved.bottom)
        assertTrue(
            m.onPointerUp(0, listOf(Triple(1, 200f, 200f)), current)
        )
        assertEquals(CropTouchMode.RESIZE_BOTTOM_RIGHT, m.mode)
        // 接续手指右移 50，右边界再扩 50
        assertBounds(
            CropBounds(100f, 100f, 600f, 450f),
            m.onMove(250f, 200f, display(), ratio = 0f, fixedRatio = false)
        )
    }
}
