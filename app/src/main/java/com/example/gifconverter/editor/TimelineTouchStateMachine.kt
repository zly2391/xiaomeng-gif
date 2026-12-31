package com.example.gifconverter.editor

import kotlin.math.abs

/**
 * 时间线触摸状态机（纯逻辑可单测，仿 ScrubSession 模式）。
 *
 * TimelineView 只做事件翻译（MotionEvent → 本类方法、片段命中判定、
 * 双指指距计算）与意图执行（回调 listener、Handler 长按计时、
 * requestDisallowInterceptTouchEvent、缩略图换档重载、invalidate）；
 * 手势状态、阈值判定与位置/缩放数学全部在此。
 *
 * 已验证语义逐字迁移（阈值常量由 View 按 dp 换算后传入，数值口径不变）：
 * - 按下片段：长按待定（300ms 计时在 View），移动超 slop 转拖动；
 * - 按下空白：立即拖动，松手未移动视为轻点定位；
 * - 双指捏合缩放 pixelsPerMs，松一指剩余手指无缝接续拖动；
 * - 拖动锚点为按下点（lastTouchX 不随移动更新），位置经吸附后上报，
 *   毫秒未变不重复上报。
 *
 * 阶段5 修复的三处串扰：
 * - 第二指落下仅在确实拖动中才发 [Intent.DragEnd]（长按待定/已长按
 *   未开拖动会话，不再无条件 end 打断 scrubbing 状态）；
 * - ACTION_CANCEL 只收尾（拖动中发 DragEnd 关会话），绝不轻点 seek/点选；
 * - 长按已触发后移动超 slop 同样转拖动（旧写法长按后手指被锁死）。
 */
class TimelineTouchStateMachine(
    private val longPressSlopPx: Float,
    private val dragMovedThresholdPx: Float
) {

    enum class State { IDLE, PENDING_SEGMENT, LONG_PRESSED, DRAGGING, PINCHING }

    /** View 需执行的副作用意图，按列表顺序执行。 */
    sealed interface Intent {
        /** 安排长按计时（View postDelayed，到期调 onLongPressFired）。 */
        data object ScheduleLongPress : Intent

        /** 取消长按计时（View removeCallbacks）。 */
        data object CancelLongPress : Intent

        /** 长按触发：选中该片段（View 更新选中态并回调 onSegmentClick）。 */
        data class LongPressSegment(val segmentId: Long) : Intent

        /** 拖动会话开始（回调 onDraggingStart）。 */
        data object DragStart : Intent

        /** 拖动会话结束（回调 onDraggingEnd）。 */
        data object DragEnd : Intent

        /** 上报滚动/定位位置（回调 onTimelineScroll）。 */
        data class ScrollTo(val positionMs: Float) : Intent

        /** 轻点片段（回调 onSegmentClick，ScrollTo 已先行）。 */
        data class SegmentTap(val segmentId: Long) : Intent

        /** 空白轻点（回调 onEmptyAreaClick，ScrollTo 已先行）。 */
        data class EmptyTap(val positionMs: Float) : Intent

        /** 捏合结束：View 检查缩放档位，跨档重载缩略图。 */
        data object PinchEnded : Intent

        /** parent.requestDisallowInterceptTouchEvent(disallow)。 */
        data class DisallowIntercept(val disallow: Boolean) : Intent

        /** 请求重绘。 */
        data object Invalidate : Intent
    }

    var state: State = State.IDLE
        private set

    val isDragging: Boolean get() = state == State.DRAGGING
    val isPinching: Boolean get() = state == State.PINCHING

    /** 拖动中是否真的移动过（区分轻点定位与拖动滚动、控制浮层预览）。 */
    var draggingMoved: Boolean = false
        private set

    /** 当前播放头合成位置（毫秒）；播放推进由 View 经 [setPositionMs] 同步。 */
    var currentPositionMs: Float = 0f
        private set

    /** 当前缩放（像素/毫秒），捏合在此更新，恢复缩放经 [setPixelsPerMs]。 */
    var pixelsPerMs: Float = DEFAULT_PIXELS_PER_MS
        private set

    /** 合成总时长（毫秒），View 在片段/时长变化时同步。 */
    var compositionDurationMs: Long = 0L

    /** 拖动位置吸附（片段边界），View 注入；默认不吸附。 */
    var snapper: (Long) -> Long = { it }

    private var pendingSegmentId: Long? = null
    private var longPressInitialX = 0f
    private var longPressInitialY = 0f
    private var lastTouchX = 0f
    private var lastTouchPositionMs = 0f
    private var lastEmittedDragMs = Long.MIN_VALUE
    private var lastTouchDistance = 0f

    fun setPositionMs(positionMs: Float) {
        currentPositionMs = positionMs
    }

    /** 恢复缩放（旋转后）：钳制到合法范围，非法值忽略。返回是否生效。 */
    fun setPixelsPerMs(value: Float): Boolean {
        if (!value.isFinite() || value <= 0f) return false
        pixelsPerMs = value.coerceIn(MIN_PIXELS_PER_MS, MAX_PIXELS_PER_MS)
        return true
    }

    /**
     * 第一指落下。[hitSegmentId] 为 View 命中判定的片段 id（null=空白），
     * [withinWidth] 为 x 是否在 View 宽度内。返回意图为空表示未消费。
     */
    fun onDown(x: Float, y: Float, hitSegmentId: Long?, withinWidth: Boolean): List<Intent> {
        if (state == State.PINCHING) return emptyList()
        if (hitSegmentId != null) {
            state = State.PENDING_SEGMENT
            pendingSegmentId = hitSegmentId
            longPressInitialX = x
            longPressInitialY = y
            return listOf(Intent.ScheduleLongPress)
        }
        if (withinWidth) {
            beginDrag(anchorX = x, moved = false)
            return listOf(Intent.DisallowIntercept(true), Intent.DragStart)
        }
        return emptyList()
    }

    /**
     * 第二指落下（[pointerCount] 含新手指，[distancePx] 为双指指距）。
     * 仅双指进入捏合；三指以上忽略（既有语义）。
     * 修复：仅拖动中才 DragEnd，长按待定/已长按只取消计时不发 end。
     */
    fun onPointerDown(pointerCount: Int, distancePx: Float): List<Intent> {
        if (pointerCount != 2) return emptyList()
        val intents = mutableListOf<Intent>()
        if (state == State.PENDING_SEGMENT || state == State.LONG_PRESSED) {
            intents += Intent.CancelLongPress
        }
        if (state == State.DRAGGING) {
            intents += Intent.DragEnd
        }
        state = State.PINCHING
        pendingSegmentId = null
        draggingMoved = false
        lastTouchDistance = distancePx
        return intents
    }

    /** 长按计时到期：仍待定才触发选中，已转拖动/捏合则无事发生。 */
    fun onLongPressFired(): List<Intent> {
        if (state != State.PENDING_SEGMENT) return emptyList()
        val segmentId = pendingSegmentId ?: return emptyList()
        state = State.LONG_PRESSED
        return listOf(Intent.LongPressSegment(segmentId), Intent.Invalidate)
    }

    /**
     * 手指移动。[pointerCount] 与 [pinchDistancePx] 仅捏合时用。
     * 长按待定/已长按移动超 slop 转拖动并在同一事件内按拖动处理
     * （锚点为转换点，位置不跳变）。
     */
    fun onMove(x: Float, y: Float, pointerCount: Int, pinchDistancePx: Float): List<Intent> {
        val intents = mutableListOf<Intent>()
        if (state == State.PENDING_SEGMENT || state == State.LONG_PRESSED) {
            val dx = x - longPressInitialX
            val dy = y - longPressInitialY
            if (abs(dx) > longPressSlopPx || abs(dy) > longPressSlopPx) {
                pendingSegmentId = null
                beginDrag(anchorX = x, moved = false)
                intents += Intent.CancelLongPress
                intents += Intent.DisallowIntercept(true)
                intents += Intent.DragStart
            }
        }

        if (state == State.DRAGGING) {
            if (abs(x - lastTouchX) > dragMovedThresholdPx) {
                draggingMoved = true
            }
            val deltaX = x - lastTouchX
            var targetMs = (lastTouchPositionMs - deltaX / pixelsPerMs).toLong()
                .coerceIn(0L, compositionDurationMs)
            targetMs = snapper(targetMs)
            currentPositionMs = targetMs.toFloat()
            if (targetMs != lastEmittedDragMs) {
                lastEmittedDragMs = targetMs
                intents += Intent.ScrollTo(currentPositionMs)
            }
            intents += Intent.Invalidate
            return intents
        }

        if (state == State.PINCHING && pointerCount == 2) {
            // 指距为 0/非有限（双指重合）时保持缩放并等待重锚，
            // 避免 Infinity/NaN 污染 pixelsPerMs 使时间线报废
            pixelsPerMs = scaledPixelsPerMs(
                pixelsPerMs, lastTouchDistance, pinchDistancePx,
                MIN_PIXELS_PER_MS, MAX_PIXELS_PER_MS
            )
            if (pinchDistancePx.isFinite() && pinchDistancePx > 0f) {
                lastTouchDistance = pinchDistancePx
            }
            intents += Intent.Invalidate
            return intents
        }

        return intents
    }

    /**
     * 非最后一指抬起。[pointerCountBeforeUp] 含正在抬起的手指；
     * [remainingX] 为剩余单指的 x（剩余恰一指时由 View 传入）。
     * 捏合松一指：剩余手指无缝接续拖动，以当前播放头位置重锚不跳位。
     */
    fun onPointerUp(pointerCountBeforeUp: Int, remainingX: Float?): List<Intent> {
        if (state != State.PINCHING) return emptyList()
        val remaining = remainingPointerCountAfterUp(pointerCountBeforeUp)
        if (remaining >= 2) {
            // 三指以上松开一指仍在捏合：指距基准作废，下个 MOVE 重锚
            lastTouchDistance = 0f
            return emptyList()
        }
        lastTouchDistance = 0f
        val intents = mutableListOf<Intent>(Intent.PinchEnded)
        if (remaining == 1 && remainingX != null) {
            beginDrag(anchorX = remainingX, moved = true)
            lastEmittedDragMs = currentPositionMs.toLong()
            intents += Intent.DisallowIntercept(true)
            intents += Intent.DragStart
        } else {
            state = State.IDLE
            draggingMoved = false
        }
        return intents
    }

    /** 最后一指抬起。[viewWidthPx] 用于轻点定位换算。 */
    fun onUp(x: Float, viewWidthPx: Float): List<Intent> {
        val intents = mutableListOf<Intent>()
        when (state) {
            State.PENDING_SEGMENT -> {
                val segmentId = pendingSegmentId
                intents += Intent.CancelLongPress
                if (segmentId != null) {
                    val tapMs = tapPositionMs(x, viewWidthPx)
                    currentPositionMs = tapMs
                    intents += Intent.Invalidate
                    intents += Intent.ScrollTo(tapMs)
                    intents += Intent.SegmentTap(segmentId)
                }
            }
            State.LONG_PRESSED -> {
                // 长按已选中，松手不再轻点定位
                intents += Intent.CancelLongPress
            }
            State.DRAGGING -> {
                if (!draggingMoved) {
                    val tapMs = tapPositionMs(x, viewWidthPx)
                    currentPositionMs = tapMs
                    intents += Intent.Invalidate
                    intents += Intent.ScrollTo(tapMs)
                    intents += Intent.EmptyTap(tapMs)
                }
                intents += Intent.DragEnd
            }
            State.PINCHING -> intents += Intent.PinchEnded
            State.IDLE -> Unit
        }
        resetGesture()
        intents += Intent.DisallowIntercept(false)
        return intents
    }

    /**
     * 手势取消：只收尾，绝不轻点 seek/点选（修复旧写法 CANCEL 仍定位）。
     * 拖动中发 DragEnd 关闭 scrubbing 会话，位置停在最后拖动处。
     */
    fun onCancel(): List<Intent> {
        val intents = mutableListOf<Intent>()
        when (state) {
            State.PENDING_SEGMENT, State.LONG_PRESSED ->
                intents += Intent.CancelLongPress
            State.DRAGGING -> intents += Intent.DragEnd
            State.PINCHING -> intents += Intent.PinchEnded
            State.IDLE -> Unit
        }
        resetGesture()
        intents += Intent.DisallowIntercept(false)
        return intents
    }

    /** View detach 等异常路径：静默复位，不发任何回调意图。 */
    fun reset() {
        resetGesture()
    }

    private fun beginDrag(anchorX: Float, moved: Boolean) {
        state = State.DRAGGING
        draggingMoved = moved
        lastTouchX = anchorX
        lastTouchPositionMs = currentPositionMs
        lastEmittedDragMs = Long.MIN_VALUE
    }

    private fun resetGesture() {
        state = State.IDLE
        pendingSegmentId = null
        draggingMoved = false
        lastTouchDistance = 0f
    }

    private fun tapPositionMs(x: Float, viewWidthPx: Float): Float =
        (currentPositionMs + (x - viewWidthPx / 2) / pixelsPerMs)
            .coerceIn(0f, compositionDurationMs.toFloat())

    companion object {
        const val MIN_PIXELS_PER_MS = 0.005f
        const val MAX_PIXELS_PER_MS = 2.0f

        /** 长按超时（毫秒），计时由 View 的 Handler 执行。 */
        const val LONG_PRESS_TIMEOUT_MS = 300L
    }
}
