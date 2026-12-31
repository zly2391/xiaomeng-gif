package com.example.gifconverter.editor

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 裁剪框纯逻辑矩形（像素，View 坐标系），替代 android.graphics.RectF 供单测。 */
class CropBounds(
    var left: Float = 0f,
    var top: Float = 0f,
    var right: Float = 0f,
    var bottom: Float = 0f
) {
    fun width(): Float = right - left
    fun height(): Float = bottom - top

    fun set(l: Float, t: Float, r: Float, b: Float) {
        left = l
        top = t
        right = r
        bottom = b
    }

    fun setFrom(other: CropBounds) = set(other.left, other.top, other.right, other.bottom)

    override fun toString(): String = "CropBounds($left,$top,$right,$bottom)"
}

/** 裁剪触摸模式：整框拖动 / 四角缩放 / 四边缩放。 */
enum class CropTouchMode {
    NONE, DRAG,
    RESIZE_TOP_LEFT, RESIZE_TOP_RIGHT, RESIZE_BOTTOM_LEFT, RESIZE_BOTTOM_RIGHT,
    RESIZE_TOP, RESIZE_BOTTOM, RESIZE_LEFT, RESIZE_RIGHT
}

/**
 * 裁剪触摸状态机（纯逻辑可单测，仿 ScrubSession 模式）。
 *
 * CropView 只做事件翻译（MotionEvent → 本类方法、pointerId 查坐标、
 * RectF ↔ CropBounds 拷贝）与绘制；命中判定、拖动/缩放几何与
 * 多指跟踪全部在此。几何公式自 CropView.handleTouchMove 逐字迁移，
 * 阈值（触摸区/最小框）由 View 按 dp 换算后传入。
 *
 * 阶段5 修复：跟踪 activePointerId。旧写法只用 event.x/y（恒为
 * pointer 0），第一指抬起后第二指成为 pointer 0，坐标突变使
 * 裁剪框跳变。现在：第二指落下不抢占；活跃指抬起时剩余手指
 * 接续并以当前裁剪框+其坐标重锚，框不跳变；非活跃指抬起忽略。
 */
class CropTouchStateMachine(
    private val cornerTouchAreaPx: Float,
    private val minCropSizePx: Float
) {

    var mode: CropTouchMode = CropTouchMode.NONE
        private set

    /** 当前驱动裁剪的手指 id，-1 表示无（对应 MotionEvent.INVALID_POINTER_ID）。 */
    var activePointerId: Int = INVALID_POINTER_ID
        private set

    val isActive: Boolean get() = mode != CropTouchMode.NONE

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val initialCrop = CropBounds()
    private val resultCrop = CropBounds()

    /**
     * 第一指落下：命中判定后开始拖动/缩放。返回是否消费
     * （NONE 不消费，事件透传给下层播放按钮等）。
     */
    fun onDown(pointerId: Int, x: Float, y: Float, crop: CropBounds): Boolean {
        mode = hitTest(x, y, crop)
        if (mode == CropTouchMode.NONE) {
            activePointerId = INVALID_POINTER_ID
            return false
        }
        activePointerId = pointerId
        lastTouchX = x
        lastTouchY = y
        initialCrop.setFrom(crop)
        return true
    }

    /**
     * 后续手指落下：不抢占活跃指（裁剪是单指手势，第二指仅防跳变）。
     * 已有活跃指时消费事件保持手势流完整；无活跃指时不消费。
     */
    fun onPointerDown(): Boolean = isActive

    /**
     * 活跃指移动到 ([x],[y])：按按下时裁剪框+总位移计算新框
     * （绝对映射不累积误差）。返回复用 holder，调用方须立即拷贝；
     * 无活跃手势返回 null。[display] 为视频显示区域，
     * [ratio]/[fixedRatio] 为当前宽高比约束。
     */
    fun onMove(
        x: Float,
        y: Float,
        display: CropBounds,
        ratio: Float,
        fixedRatio: Boolean
    ): CropBounds? {
        if (!isActive) return null
        computeCrop(
            mode = mode,
            dx = x - lastTouchX,
            dy = y - lastTouchY,
            init = initialCrop,
            display = display,
            minCropSizePx = minCropSizePx,
            ratio = ratio,
            fixedRatio = fixedRatio,
            out = resultCrop
        )
        return resultCrop
    }

    /**
     * 一指抬起（非最后一指）。[remaining] 为剩余手指
     * (pointerId, x, y) 列表，[currentCrop] 为当前裁剪框。
     * - 抬起的不是活跃指：忽略，继续跟踪原手指；
     * - 活跃指抬起且有剩余手指：第一根剩余手指接续，
     *   以其坐标与当前框重锚，模式不变、框不跳变；
     * - 无剩余手指：结束手势。
     * 返回手势是否仍在继续。
     */
    fun onPointerUp(
        upPointerId: Int,
        remaining: List<Triple<Int, Float, Float>>,
        currentCrop: CropBounds
    ): Boolean {
        if (!isActive) return false
        if (upPointerId != activePointerId) return true
        val next = remaining.firstOrNull()
        if (next == null) {
            reset()
            return false
        }
        activePointerId = next.first
        lastTouchX = next.second
        lastTouchY = next.third
        initialCrop.setFrom(currentCrop)
        return true
    }

    /** 最后一指抬起或手势取消：结束手势。返回此前是否活跃。 */
    fun onUpOrCancel(): Boolean {
        val wasActive = isActive
        reset()
        return wasActive
    }

    fun reset() {
        mode = CropTouchMode.NONE
        activePointerId = INVALID_POINTER_ID
    }

    /**
     * 命中判定（自 CropView.getTouchMode 逐字迁移）：
     * 小框内部优先整框拖动（贴近角点才缩放）；大框角 > 边 > 内部；
     * 边命中要求投影落在线段范围内，框外远处不误触发。
     */
    fun hitTest(x: Float, y: Float, crop: CropBounds): CropTouchMode {
        val area = cornerTouchAreaPx
        val left = crop.left
        val top = crop.top
        val right = crop.right
        val bottom = crop.bottom
        val inside = x >= left && x <= right && y >= top && y <= bottom
        val isSmall = (right - left) <= area * 2f || (bottom - top) <= area * 2f

        if (inside && isSmall) {
            val cornerArea = area / 2f
            if (abs(x - left) < cornerArea && abs(y - top) < cornerArea) {
                return CropTouchMode.RESIZE_TOP_LEFT
            }
            if (abs(x - right) < cornerArea && abs(y - top) < cornerArea) {
                return CropTouchMode.RESIZE_TOP_RIGHT
            }
            if (abs(x - left) < cornerArea && abs(y - bottom) < cornerArea) {
                return CropTouchMode.RESIZE_BOTTOM_LEFT
            }
            if (abs(x - right) < cornerArea && abs(y - bottom) < cornerArea) {
                return CropTouchMode.RESIZE_BOTTOM_RIGHT
            }
            return CropTouchMode.DRAG
        }

        if (abs(x - left) < area && abs(y - top) < area) return CropTouchMode.RESIZE_TOP_LEFT
        if (abs(x - right) < area && abs(y - top) < area) return CropTouchMode.RESIZE_TOP_RIGHT
        if (abs(x - left) < area && abs(y - bottom) < area) {
            return CropTouchMode.RESIZE_BOTTOM_LEFT
        }
        if (abs(x - right) < area && abs(y - bottom) < area) {
            return CropTouchMode.RESIZE_BOTTOM_RIGHT
        }

        if (abs(y - top) < area && x in left..right) return CropTouchMode.RESIZE_TOP
        if (abs(y - bottom) < area && x in left..right) return CropTouchMode.RESIZE_BOTTOM
        if (abs(x - left) < area && y in top..bottom) return CropTouchMode.RESIZE_LEFT
        if (abs(x - right) < area && y in top..bottom) return CropTouchMode.RESIZE_RIGHT

        if (inside) return CropTouchMode.DRAG

        return CropTouchMode.NONE
    }

    companion object {
        const val INVALID_POINTER_ID = -1

        /**
         * 拖动/缩放几何（自 CropView.handleTouchMove 逐字迁移）：
         * 定比时先算锚点到视频边界允许的最大合法尺寸再定位，
         * 贴边整体缩小不逐坐标 coerce 破坏比例。
         */
        fun computeCrop(
            mode: CropTouchMode,
            dx: Float,
            dy: Float,
            init: CropBounds,
            display: CropBounds,
            minCropSizePx: Float,
            ratio: Float,
            fixedRatio: Boolean,
            out: CropBounds
        ) {
            val minX = display.left
            val minY = display.top
            val maxX = display.right
            val maxY = display.bottom
            val minCropSize = minCropSizePx

            fun cornerResize(
                anchorX: Float, anchorY: Float, desiredWidth: Float,
                growLeft: Boolean, growUp: Boolean
            ) {
                val maxWidthByX = if (growLeft) anchorX - minX else maxX - anchorX
                val maxHeightByY = if (growUp) anchorY - minY else maxY - anchorY
                val maxWidth = max(0f, min(maxWidthByX, maxHeightByY * ratio))
                val minWidth = max(minCropSize, minCropSize * ratio)
                val width = desiredWidth.coerceIn(min(minWidth, maxWidth), maxWidth)
                val height = width / ratio
                out.left = if (growLeft) anchorX - width else anchorX
                out.right = if (growLeft) anchorX else anchorX + width
                out.top = if (growUp) anchorY - height else anchorY
                out.bottom = if (growUp) anchorY else anchorY + height
            }

            when (mode) {
                CropTouchMode.DRAG -> {
                    var newLeft = init.left + dx
                    var newTop = init.top + dy
                    newLeft = max(minX, min(newLeft, maxX - init.width()))
                    newTop = max(minY, min(newTop, maxY - init.height()))
                    out.set(newLeft, newTop, newLeft + init.width(), newTop + init.height())
                }

                CropTouchMode.RESIZE_TOP_LEFT -> {
                    if (fixedRatio) {
                        cornerResize(
                            init.right, init.bottom, init.right - (init.left + dx),
                            growLeft = true, growUp = true
                        )
                    } else {
                        out.left = max(minX, min(init.left + dx, init.right - minCropSize))
                        out.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                        out.right = init.right
                        out.bottom = init.bottom
                    }
                }

                CropTouchMode.RESIZE_TOP_RIGHT -> {
                    if (fixedRatio) {
                        cornerResize(
                            init.left, init.bottom, (init.right + dx) - init.left,
                            growLeft = false, growUp = true
                        )
                    } else {
                        out.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                        out.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                        out.left = init.left
                        out.bottom = init.bottom
                    }
                }

                CropTouchMode.RESIZE_BOTTOM_LEFT -> {
                    if (fixedRatio) {
                        cornerResize(
                            init.right, init.top, init.right - (init.left + dx),
                            growLeft = true, growUp = false
                        )
                    } else {
                        out.left = max(minX, min(init.left + dx, init.right - minCropSize))
                        out.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                        out.right = init.right
                        out.top = init.top
                    }
                }

                CropTouchMode.RESIZE_BOTTOM_RIGHT -> {
                    if (fixedRatio) {
                        cornerResize(
                            init.left, init.top, (init.right + dx) - init.left,
                            growLeft = false, growUp = false
                        )
                    } else {
                        out.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                        out.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                        out.left = init.left
                        out.top = init.top
                    }
                }

                CropTouchMode.RESIZE_TOP -> {
                    if (fixedRatio) {
                        val maxHeight = max(0f, min(init.bottom - minY, (maxX - minX) / ratio))
                        val minHeight = max(minCropSize, minCropSize / ratio)
                        val height = (init.bottom - (init.top + dy))
                            .coerceIn(min(minHeight, maxHeight), maxHeight)
                        val width = height * ratio
                        val centerX = (init.left + init.right) / 2f
                        out.left = (centerX - width / 2f).coerceIn(minX, max(minX, maxX - width))
                        out.right = out.left + width
                        out.bottom = init.bottom
                        out.top = init.bottom - height
                    } else {
                        out.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                        out.left = init.left
                        out.right = init.right
                        out.bottom = init.bottom
                    }
                }

                CropTouchMode.RESIZE_BOTTOM -> {
                    if (fixedRatio) {
                        val maxHeight = max(0f, min(maxY - init.top, (maxX - minX) / ratio))
                        val minHeight = max(minCropSize, minCropSize / ratio)
                        val height = ((init.bottom + dy) - init.top)
                            .coerceIn(min(minHeight, maxHeight), maxHeight)
                        val width = height * ratio
                        val centerX = (init.left + init.right) / 2f
                        out.left = (centerX - width / 2f).coerceIn(minX, max(minX, maxX - width))
                        out.right = out.left + width
                        out.top = init.top
                        out.bottom = init.top + height
                    } else {
                        out.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                        out.left = init.left
                        out.right = init.right
                        out.top = init.top
                    }
                }

                CropTouchMode.RESIZE_LEFT -> {
                    if (fixedRatio) {
                        val maxWidth = max(0f, min(init.right - minX, (maxY - minY) * ratio))
                        val minWidth = max(minCropSize, minCropSize * ratio)
                        val width = (init.right - (init.left + dx))
                            .coerceIn(min(minWidth, maxWidth), maxWidth)
                        val height = width / ratio
                        val centerY = (init.top + init.bottom) / 2f
                        out.top = (centerY - height / 2f).coerceIn(minY, max(minY, maxY - height))
                        out.bottom = out.top + height
                        out.right = init.right
                        out.left = init.right - width
                    } else {
                        out.left = max(minX, min(init.left + dx, init.right - minCropSize))
                        out.top = init.top
                        out.bottom = init.bottom
                        out.right = init.right
                    }
                }

                CropTouchMode.RESIZE_RIGHT -> {
                    if (fixedRatio) {
                        val maxWidth = max(0f, min(maxX - init.left, (maxY - minY) * ratio))
                        val minWidth = max(minCropSize, minCropSize * ratio)
                        val width = ((init.right + dx) - init.left)
                            .coerceIn(min(minWidth, maxWidth), maxWidth)
                        val height = width / ratio
                        val centerY = (init.top + init.bottom) / 2f
                        out.top = (centerY - height / 2f).coerceIn(minY, max(minY, maxY - height))
                        out.bottom = out.top + height
                        out.left = init.left
                        out.right = init.left + width
                    } else {
                        out.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                        out.top = init.top
                        out.bottom = init.bottom
                        out.left = init.left
                    }
                }

                CropTouchMode.NONE -> out.setFrom(init)
            }
        }
    }
}
