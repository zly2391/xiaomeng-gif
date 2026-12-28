package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class CropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class AspectRatio(val ratio: Float, val description: String) {
        FREE(0f, "自由"),
        ASPECT_1_1(1f, "1:1"),
        ASPECT_3_4(3f / 4f, "3:4"),
        ASPECT_4_3(4f / 3f, "4:3"),
        ASPECT_9_16(9f / 16f, "9:16"),
        ASPECT_16_9(16f / 9f, "16:9"),
        ASPECT_1_2(1f / 2f, "1:2"),
        ASPECT_2_1(2f, "2:1")
    }

    private var currentAspectRatio = AspectRatio.FREE
    private var cropRect = RectF()
    // 预分配 overlay Path，避免 onDraw 每帧新建
    private val overlayPath = Path()
    private var videoDisplayRect = RectF()
    private var videoWidth = 0
    private var videoHeight = 0
    private var hasVideoSize = false
    // 裁剪框是否已建立（首次初始化/恢复/用户拖动后为 true）；已建立后
    // onSizeChanged 与重复 setVideoSize 只按归一化坐标映射，不再重置。
    private var cropInitialized = false
    // 用户是否手动调整过（或恢复了已保存的裁剪框）；纯自动初始化的框在
    // 首次拿到真实视频尺寸时允许按真实比例重算。
    private var cropUserModified = false
    // 视图/视频尺寸未就绪时先存下的归一化裁剪框（状态恢复用），就绪后应用。
    private var pendingNormalizedCrop: FloatArray? = null

    private val overlayPaint = Paint().apply {
        color = Color.BLACK
        alpha = 200
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint().apply {
        color = Color.WHITE
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val cornerPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val cornerStrokePaint = Paint().apply {
        color = Color.WHITE
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val gridPaint = Paint().apply {
        color = Color.WHITE
        alpha = 80
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    private val videoBorderPaint = Paint().apply {
        color = Color.parseColor("#40FFFFFF")
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    private var touchMode = TouchMode.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialCropRect = RectF()

    private val density = resources.displayMetrics.density
    private val cornerSize = 10f * density
    private val cornerTouchArea = 24f * density
    private val cornerStrokeLength = 24f * density
    private val edgeHandleLength = 24f * density
    private val minCropSize = 40f * density

    private enum class TouchMode {
        NONE, DRAG,
        RESIZE_TOP_LEFT, RESIZE_TOP_RIGHT, RESIZE_BOTTOM_LEFT, RESIZE_BOTTOM_RIGHT,
        RESIZE_TOP, RESIZE_BOTTOM, RESIZE_LEFT, RESIZE_RIGHT
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        // STATE_READY 会重复回调：已有裁剪框时只映射，不重置用户裁剪
        val previousNormalized = currentNormalizedOrNull()
        val firstVideoSize = !hasVideoSize
        videoWidth = width
        videoHeight = height
        hasVideoSize = true
        updateVideoDisplayRect()
        val pending = pendingNormalizedCrop
        when {
            pending != null -> if (applyNormalizedCrop(pending)) pendingNormalizedCrop = null
            // 首次拿到真实视频尺寸且框只是自动初始化的：按真实比例重算
            firstVideoSize && !cropUserModified -> updateCropRect()
            previousNormalized != null -> applyNormalizedCrop(previousNormalized)
            else -> updateCropRect()
        }
        invalidate()
    }

    /** 用户主动切换宽高比时才重置为该比例的居中框（既有行为） */
    fun setAspectRatio(aspectRatio: AspectRatio) {
        currentAspectRatio = aspectRatio
        pendingNormalizedCrop = null
        updateCropRect()
        invalidate()
    }

    fun getCurrentAspectRatio(): AspectRatio = currentAspectRatio

    fun getCropRect(): RectF = RectF(cropRect)

    /** 视频尺寸与裁剪框都就绪才可保存；未就绪时禁止回传全幅假成功 */
    fun isReady(): Boolean =
        hasVideoSize && cropInitialized &&
            videoDisplayRect.width() > 0f && videoDisplayRect.height() > 0f

    /**
     * 设置归一化裁剪框（状态恢复用）。显示区域未就绪时先暂存，
     * 在 onSizeChanged/setVideoSize 就绪后应用。非法值忽略。
     */
    fun setNormalizedCropRect(left: Float, top: Float, right: Float, bottom: Float) {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        if (r <= l || b <= t) return
        cropUserModified = true
        val normalized = floatArrayOf(l, t, r, b)
        if (!applyNormalizedCrop(normalized)) {
            pendingNormalizedCrop = normalized
        }
        invalidate()
    }

    /** 未就绪返回 null，调用方必须拦截保存，不得当作全幅裁剪持久化 */
    fun getNormalizedCropRect(): FloatArray? {
        if (!isReady()) return null
        return currentNormalizedOrNull()
    }

    /** 状态保存用：未就绪时也返回暂存的恢复框，避免旋转时二次丢失 */
    fun peekNormalizedCropRect(): FloatArray? = currentNormalizedOrNull()

    private fun currentNormalizedOrNull(): FloatArray? {
        if (!cropInitialized ||
            videoDisplayRect.width() <= 0f || videoDisplayRect.height() <= 0f
        ) {
            return pendingNormalizedCrop?.copyOf()
        }
        val left = (cropRect.left - videoDisplayRect.left) / videoDisplayRect.width()
        val top = (cropRect.top - videoDisplayRect.top) / videoDisplayRect.height()
        val right = (cropRect.right - videoDisplayRect.left) / videoDisplayRect.width()
        val bottom = (cropRect.bottom - videoDisplayRect.top) / videoDisplayRect.height()
        return floatArrayOf(
            left.coerceIn(0f, 1f),
            top.coerceIn(0f, 1f),
            right.coerceIn(0f, 1f),
            bottom.coerceIn(0f, 1f)
        )
    }

    private fun applyNormalizedCrop(normalized: FloatArray): Boolean {
        if (normalized.size < 4 ||
            videoDisplayRect.width() <= 0f || videoDisplayRect.height() <= 0f
        ) {
            return false
        }
        cropRect.set(
            videoDisplayRect.left + normalized[0] * videoDisplayRect.width(),
            videoDisplayRect.top + normalized[1] * videoDisplayRect.height(),
            videoDisplayRect.left + normalized[2] * videoDisplayRect.width(),
            videoDisplayRect.top + normalized[3] * videoDisplayRect.height()
        )
        cropInitialized = true
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 先按旧显示区域取归一化坐标，尺寸变化（旋转/分屏）后映射回新区域
        val previousNormalized = currentNormalizedOrNull()
        updateVideoDisplayRect()
        val pending = pendingNormalizedCrop
        when {
            pending != null -> if (applyNormalizedCrop(pending)) pendingNormalizedCrop = null
            previousNormalized != null -> applyNormalizedCrop(previousNormalized)
            else -> updateCropRect()
        }
    }

    private fun updateVideoDisplayRect() {
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        if (viewWidth <= 0 || viewHeight <= 0) return

        if (!hasVideoSize || videoWidth <= 0 || videoHeight <= 0) {
            videoDisplayRect.set(0f, 0f, viewWidth, viewHeight)
            return
        }

        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val viewAspect = viewWidth / viewHeight

        val displayWidth: Float
        val displayHeight: Float

        if (videoAspect > viewAspect) {
            displayWidth = viewWidth
            displayHeight = viewWidth / videoAspect
        } else {
            displayHeight = viewHeight
            displayWidth = viewHeight * videoAspect
        }

        val left = (viewWidth - displayWidth) / 2f
        val top = (viewHeight - displayHeight) / 2f

        videoDisplayRect.set(left, top, left + displayWidth, top + displayHeight)
    }

    /** 仅首次初始化或用户主动切换宽高比时调用；已建立的框走归一化映射 */
    private fun updateCropRect() {
        if (videoDisplayRect.width() <= 0f || videoDisplayRect.height() <= 0f) return
        cropInitialized = true

        if (currentAspectRatio == AspectRatio.FREE) {
            cropRect.set(videoDisplayRect)
        } else {
            val ratio = currentAspectRatio.ratio
            val videoRectWidth = videoDisplayRect.width()
            val videoRectHeight = videoDisplayRect.height()

            val cropWidth: Float
            val cropHeight: Float

            if (ratio >= videoRectWidth / videoRectHeight) {
                cropWidth = videoRectWidth
                cropHeight = cropWidth / ratio
            } else {
                cropHeight = videoRectHeight
                cropWidth = cropHeight * ratio
            }

            val left = videoDisplayRect.left + (videoRectWidth - cropWidth) / 2f
            val top = videoDisplayRect.top + (videoRectHeight - cropHeight) / 2f

            cropRect.set(left, top, left + cropWidth, top + cropHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        drawOverlay(canvas, viewWidth, viewHeight)
        drawGrid(canvas)
        drawBorder(canvas)
        drawCorners(canvas)
        drawEdgeHandles(canvas)
    }

    private fun drawOverlay(canvas: Canvas, viewWidth: Float, viewHeight: Float) {
        overlayPath.reset()
        overlayPath.addRect(0f, 0f, viewWidth, viewHeight, Path.Direction.CW)
        overlayPath.addRect(cropRect, Path.Direction.CCW)
        canvas.drawPath(overlayPath, overlayPaint)
    }

    private fun drawGrid(canvas: Canvas) {
        val lines = 2
        val cellWidth = cropRect.width() / (lines + 1)
        val cellHeight = cropRect.height() / (lines + 1)

        for (i in 1..lines) {
            val x = cropRect.left + cellWidth * i
            canvas.drawLine(x, cropRect.top, x, cropRect.bottom, gridPaint)
        }

        for (i in 1..lines) {
            val y = cropRect.top + cellHeight * i
            canvas.drawLine(cropRect.left, y, cropRect.right, y, gridPaint)
        }
    }

    private fun drawBorder(canvas: Canvas) {
        canvas.drawRect(cropRect, borderPaint)
    }

    private fun drawCorners(canvas: Canvas) {
        val size = cornerSize
        val strokeLength = cornerStrokeLength

        val left = cropRect.left
        val top = cropRect.top
        val right = cropRect.right
        val bottom = cropRect.bottom

        canvas.drawLine(left, top + strokeLength, left, top, cornerStrokePaint)
        canvas.drawLine(left, top, left + strokeLength, top, cornerStrokePaint)

        canvas.drawLine(right, top + strokeLength, right, top, cornerStrokePaint)
        canvas.drawLine(right - strokeLength, top, right, top, cornerStrokePaint)

        canvas.drawLine(left, bottom - strokeLength, left, bottom, cornerStrokePaint)
        canvas.drawLine(left, bottom, left + strokeLength, bottom, cornerStrokePaint)

        canvas.drawLine(right, bottom - strokeLength, right, bottom, cornerStrokePaint)
        canvas.drawLine(right - strokeLength, bottom, right, bottom, cornerStrokePaint)

        canvas.drawRect(left - size / 2, top - size / 2, left + size / 2, top + size / 2, cornerPaint)
        canvas.drawRect(right - size / 2, top - size / 2, right + size / 2, top + size / 2, cornerPaint)
        canvas.drawRect(left - size / 2, bottom - size / 2, left + size / 2, bottom + size / 2, cornerPaint)
        canvas.drawRect(right - size / 2, bottom - size / 2, right + size / 2, bottom + size / 2, cornerPaint)
    }

    private fun drawEdgeHandles(canvas: Canvas) {
        // 四边中点各画一个短条，提示左右/上下边可以拖动
        val halfLength = edgeHandleLength / 2f
        val thickness = 3f * density
        val centerX = (cropRect.left + cropRect.right) / 2f
        val centerY = (cropRect.top + cropRect.bottom) / 2f

        canvas.drawRect(cropRect.left - thickness, centerY - halfLength, cropRect.left + thickness, centerY + halfLength, cornerPaint)
        canvas.drawRect(cropRect.right - thickness, centerY - halfLength, cropRect.right + thickness, centerY + halfLength, cornerPaint)
        canvas.drawRect(centerX - halfLength, cropRect.top - thickness, centerX + halfLength, cropRect.top + thickness, cornerPaint)
        canvas.drawRect(centerX - halfLength, cropRect.bottom - thickness, centerX + halfLength, cropRect.bottom + thickness, cornerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                touchMode = getTouchMode(x, y)
                if (touchMode != TouchMode.NONE) {
                    lastTouchX = x
                    lastTouchY = y
                    initialCropRect.set(cropRect)
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (touchMode != TouchMode.NONE) {
                    cropUserModified = true
                    handleTouchMove(x - lastTouchX, y - lastTouchY)
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchMode = TouchMode.NONE
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }

        return super.onTouchEvent(event)
    }

    private fun getTouchMode(x: Float, y: Float): TouchMode {
        val area = cornerTouchArea
        val left = cropRect.left
        val top = cropRect.top
        val right = cropRect.right
        val bottom = cropRect.bottom
        val inside = x >= left && x <= right && y >= top && y <= bottom
        val isSmall = (right - left) <= area * 2f || (bottom - top) <= area * 2f

        // 小框：内部优先 DRAG，避免整框被边带吞掉拖不动；
        // 只有贴近角点（半个触摸区内）才按角拖动缩放
        if (inside && isSmall) {
            val cornerArea = area / 2f
            if (abs(x - left) < cornerArea && abs(y - top) < cornerArea) return TouchMode.RESIZE_TOP_LEFT
            if (abs(x - right) < cornerArea && abs(y - top) < cornerArea) return TouchMode.RESIZE_TOP_RIGHT
            if (abs(x - left) < cornerArea && abs(y - bottom) < cornerArea) return TouchMode.RESIZE_BOTTOM_LEFT
            if (abs(x - right) < cornerArea && abs(y - bottom) < cornerArea) return TouchMode.RESIZE_BOTTOM_RIGHT
            return TouchMode.DRAG
        }

        if (abs(x - left) < area && abs(y - top) < area) return TouchMode.RESIZE_TOP_LEFT
        if (abs(x - right) < area && abs(y - top) < area) return TouchMode.RESIZE_TOP_RIGHT
        if (abs(x - left) < area && abs(y - bottom) < area) return TouchMode.RESIZE_BOTTOM_LEFT
        if (abs(x - right) < area && abs(y - bottom) < area) return TouchMode.RESIZE_BOTTOM_RIGHT

        // 边命中要求投影落在线段范围内，框外远处按下不再误触发 resize
        if (abs(y - top) < area && x in left..right) return TouchMode.RESIZE_TOP
        if (abs(y - bottom) < area && x in left..right) return TouchMode.RESIZE_BOTTOM
        if (abs(x - left) < area && y in top..bottom) return TouchMode.RESIZE_LEFT
        if (abs(x - right) < area && y in top..bottom) return TouchMode.RESIZE_RIGHT

        if (inside) return TouchMode.DRAG

        return TouchMode.NONE
    }

    private fun handleTouchMove(dx: Float, dy: Float) {
        val minX = videoDisplayRect.left
        val minY = videoDisplayRect.top
        val maxX = videoDisplayRect.right
        val maxY = videoDisplayRect.bottom
        val ratio = currentAspectRatio.ratio
        val fixedRatio = currentAspectRatio != AspectRatio.FREE && ratio > 0f
        val init = initialCropRect

        // 定比时先算锚点到视频边界允许的最大合法尺寸，再按锚点定位，
        // 贴边时整体缩小而不是逐坐标 coerce 破坏比例
        fun cornerResize(anchorX: Float, anchorY: Float, desiredWidth: Float, growLeft: Boolean, growUp: Boolean) {
            val maxWidthByX = if (growLeft) anchorX - minX else maxX - anchorX
            val maxHeightByY = if (growUp) anchorY - minY else maxY - anchorY
            val maxWidth = max(0f, min(maxWidthByX, maxHeightByY * ratio))
            val minWidth = max(minCropSize, minCropSize * ratio)
            val width = desiredWidth.coerceIn(min(minWidth, maxWidth), maxWidth)
            val height = width / ratio
            cropRect.left = if (growLeft) anchorX - width else anchorX
            cropRect.right = if (growLeft) anchorX else anchorX + width
            cropRect.top = if (growUp) anchorY - height else anchorY
            cropRect.bottom = if (growUp) anchorY else anchorY + height
        }

        when (touchMode) {
            TouchMode.DRAG -> {
                var newLeft = init.left + dx
                var newTop = init.top + dy
                newLeft = max(minX, min(newLeft, maxX - init.width()))
                newTop = max(minY, min(newTop, maxY - init.height()))
                cropRect.set(newLeft, newTop, newLeft + init.width(), newTop + init.height())
            }

            TouchMode.RESIZE_TOP_LEFT -> {
                if (fixedRatio) {
                    cornerResize(init.right, init.bottom, init.right - (init.left + dx), growLeft = true, growUp = true)
                } else {
                    cropRect.left = max(minX, min(init.left + dx, init.right - minCropSize))
                    cropRect.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                    cropRect.right = init.right
                    cropRect.bottom = init.bottom
                }
            }

            TouchMode.RESIZE_TOP_RIGHT -> {
                if (fixedRatio) {
                    cornerResize(init.left, init.bottom, (init.right + dx) - init.left, growLeft = false, growUp = true)
                } else {
                    cropRect.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                    cropRect.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                    cropRect.left = init.left
                    cropRect.bottom = init.bottom
                }
            }

            TouchMode.RESIZE_BOTTOM_LEFT -> {
                if (fixedRatio) {
                    cornerResize(init.right, init.top, init.right - (init.left + dx), growLeft = true, growUp = false)
                } else {
                    cropRect.left = max(minX, min(init.left + dx, init.right - minCropSize))
                    cropRect.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                    cropRect.right = init.right
                    cropRect.top = init.top
                }
            }

            TouchMode.RESIZE_BOTTOM_RIGHT -> {
                if (fixedRatio) {
                    cornerResize(init.left, init.top, (init.right + dx) - init.left, growLeft = false, growUp = false)
                } else {
                    cropRect.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                    cropRect.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                    cropRect.left = init.left
                    cropRect.top = init.top
                }
            }

            TouchMode.RESIZE_TOP -> {
                if (fixedRatio) {
                    val maxHeight = max(0f, min(init.bottom - minY, (maxX - minX) / ratio))
                    val minHeight = max(minCropSize, minCropSize / ratio)
                    val height = (init.bottom - (init.top + dy))
                        .coerceIn(min(minHeight, maxHeight), maxHeight)
                    val width = height * ratio
                    val centerX = (init.left + init.right) / 2f
                    cropRect.left = (centerX - width / 2f).coerceIn(minX, max(minX, maxX - width))
                    cropRect.right = cropRect.left + width
                    cropRect.bottom = init.bottom
                    cropRect.top = init.bottom - height
                } else {
                    cropRect.top = max(minY, min(init.top + dy, init.bottom - minCropSize))
                    cropRect.left = init.left
                    cropRect.right = init.right
                    cropRect.bottom = init.bottom
                }
            }

            TouchMode.RESIZE_BOTTOM -> {
                if (fixedRatio) {
                    val maxHeight = max(0f, min(maxY - init.top, (maxX - minX) / ratio))
                    val minHeight = max(minCropSize, minCropSize / ratio)
                    val height = ((init.bottom + dy) - init.top)
                        .coerceIn(min(minHeight, maxHeight), maxHeight)
                    val width = height * ratio
                    val centerX = (init.left + init.right) / 2f
                    cropRect.left = (centerX - width / 2f).coerceIn(minX, max(minX, maxX - width))
                    cropRect.right = cropRect.left + width
                    cropRect.top = init.top
                    cropRect.bottom = init.top + height
                } else {
                    cropRect.bottom = min(maxY, max(init.bottom + dy, init.top + minCropSize))
                    cropRect.left = init.left
                    cropRect.right = init.right
                    cropRect.top = init.top
                }
            }

            TouchMode.RESIZE_LEFT -> {
                if (fixedRatio) {
                    val maxWidth = max(0f, min(init.right - minX, (maxY - minY) * ratio))
                    val minWidth = max(minCropSize, minCropSize * ratio)
                    val width = (init.right - (init.left + dx))
                        .coerceIn(min(minWidth, maxWidth), maxWidth)
                    val height = width / ratio
                    val centerY = (init.top + init.bottom) / 2f
                    cropRect.top = (centerY - height / 2f).coerceIn(minY, max(minY, maxY - height))
                    cropRect.bottom = cropRect.top + height
                    cropRect.right = init.right
                    cropRect.left = init.right - width
                } else {
                    cropRect.left = max(minX, min(init.left + dx, init.right - minCropSize))
                    cropRect.top = init.top
                    cropRect.bottom = init.bottom
                    cropRect.right = init.right
                }
            }

            TouchMode.RESIZE_RIGHT -> {
                if (fixedRatio) {
                    val maxWidth = max(0f, min(maxX - init.left, (maxY - minY) * ratio))
                    val minWidth = max(minCropSize, minCropSize * ratio)
                    val width = ((init.right + dx) - init.left)
                        .coerceIn(min(minWidth, maxWidth), maxWidth)
                    val height = width / ratio
                    val centerY = (init.top + init.bottom) / 2f
                    cropRect.top = (centerY - height / 2f).coerceIn(minY, max(minY, maxY - height))
                    cropRect.bottom = cropRect.top + height
                    cropRect.left = init.left
                    cropRect.right = init.left + width
                } else {
                    cropRect.right = min(maxX, max(init.right + dx, init.left + minCropSize))
                    cropRect.top = init.top
                    cropRect.bottom = init.bottom
                    cropRect.left = init.left
                }
            }

            TouchMode.NONE -> {}
        }
    }
}
