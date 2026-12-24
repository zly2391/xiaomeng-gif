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
    private var videoDisplayRect = RectF()
    private var videoWidth = 0
    private var videoHeight = 0
    private var hasVideoSize = false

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
        videoWidth = width
        videoHeight = height
        hasVideoSize = true
        updateVideoDisplayRect()
        updateCropRect()
        invalidate()
    }

    fun setAspectRatio(aspectRatio: AspectRatio) {
        currentAspectRatio = aspectRatio
        updateCropRect()
        invalidate()
    }

    fun getCurrentAspectRatio(): AspectRatio = currentAspectRatio

    fun getCropRect(): RectF = RectF(cropRect)

    fun getNormalizedCropRect(): FloatArray {
        if (!hasVideoSize || videoDisplayRect.width() <= 0f || videoDisplayRect.height() <= 0f) {
            return floatArrayOf(0f, 0f, 1f, 1f)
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateVideoDisplayRect()
        updateCropRect()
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

    private fun updateCropRect() {
        if (videoDisplayRect.width() <= 0f || videoDisplayRect.height() <= 0f) return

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
        val path = Path().apply {
            addRect(0f, 0f, viewWidth, viewHeight, Path.Direction.CW)
            addRect(cropRect, Path.Direction.CCW)
        }
        canvas.drawPath(path, overlayPaint)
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

        if (abs(x - left) < area && abs(y - top) < area) return TouchMode.RESIZE_TOP_LEFT
        if (abs(x - right) < area && abs(y - top) < area) return TouchMode.RESIZE_TOP_RIGHT
        if (abs(x - left) < area && abs(y - bottom) < area) return TouchMode.RESIZE_BOTTOM_LEFT
        if (abs(x - right) < area && abs(y - bottom) < area) return TouchMode.RESIZE_BOTTOM_RIGHT

        if (abs(y - top) < area) return TouchMode.RESIZE_TOP
        if (abs(y - bottom) < area) return TouchMode.RESIZE_BOTTOM
        if (abs(x - left) < area) return TouchMode.RESIZE_LEFT
        if (abs(x - right) < area) return TouchMode.RESIZE_RIGHT

        if (x >= left && x <= right && y >= top && y <= bottom) return TouchMode.DRAG

        return TouchMode.NONE
    }

    private fun handleTouchMove(dx: Float, dy: Float) {
        val minX = videoDisplayRect.left
        val minY = videoDisplayRect.top
        val maxX = videoDisplayRect.right
        val maxY = videoDisplayRect.bottom

        when (touchMode) {
            TouchMode.DRAG -> {
                var newLeft = initialCropRect.left + dx
                var newTop = initialCropRect.top + dy

                newLeft = max(minX, min(newLeft, maxX - initialCropRect.width()))
                newTop = max(minY, min(newTop, maxY - initialCropRect.height()))

                cropRect.set(newLeft, newTop, newLeft + initialCropRect.width(), newTop + initialCropRect.height())
            }

            TouchMode.RESIZE_TOP_LEFT -> {
                var newLeft = initialCropRect.left + dx
                var newTop = initialCropRect.top + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, initialCropRect.right - newLeft)
                    val newHeight = newWidth / ratio
                    newTop = initialCropRect.bottom - newHeight
                }

                newLeft = max(minX, min(newLeft, cropRect.right - minCropSize))
                newTop = max(minY, min(newTop, cropRect.bottom - minCropSize))

                cropRect.left = newLeft
                cropRect.top = newTop
            }

            TouchMode.RESIZE_TOP_RIGHT -> {
                var newRight = initialCropRect.right + dx
                var newTop = initialCropRect.top + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, newRight - initialCropRect.left)
                    val newHeight = newWidth / ratio
                    newTop = initialCropRect.bottom - newHeight
                }

                newRight = min(maxX, max(newRight, cropRect.left + minCropSize))
                newTop = max(minY, min(newTop, cropRect.bottom - minCropSize))

                cropRect.right = newRight
                cropRect.top = newTop
            }

            TouchMode.RESIZE_BOTTOM_LEFT -> {
                var newLeft = initialCropRect.left + dx
                var newBottom = initialCropRect.bottom + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, initialCropRect.right - newLeft)
                    val newHeight = newWidth / ratio
                    newBottom = initialCropRect.top + newHeight
                }

                newLeft = max(minX, min(newLeft, cropRect.right - minCropSize))
                newBottom = min(maxY, max(newBottom, cropRect.top + minCropSize))

                cropRect.left = newLeft
                cropRect.bottom = newBottom
            }

            TouchMode.RESIZE_BOTTOM_RIGHT -> {
                var newRight = initialCropRect.right + dx
                var newBottom = initialCropRect.bottom + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, newRight - initialCropRect.left)
                    val newHeight = newWidth / ratio
                    newBottom = initialCropRect.top + newHeight
                }

                newRight = min(maxX, max(newRight, cropRect.left + minCropSize))
                newBottom = min(maxY, max(newBottom, cropRect.top + minCropSize))

                cropRect.right = newRight
                cropRect.bottom = newBottom
            }

            TouchMode.RESIZE_TOP -> {
                var newTop = initialCropRect.top + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newHeight = max(minCropSize, initialCropRect.bottom - newTop)
                    val newWidth = newHeight * ratio
                    val centerX = (initialCropRect.left + initialCropRect.right) / 2
                    cropRect.left = centerX - newWidth / 2
                    cropRect.right = centerX + newWidth / 2
                }

                newTop = max(minY, min(newTop, cropRect.bottom - minCropSize))
                cropRect.top = newTop
            }

            TouchMode.RESIZE_BOTTOM -> {
                var newBottom = initialCropRect.bottom + dy

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newHeight = max(minCropSize, newBottom - initialCropRect.top)
                    val newWidth = newHeight * ratio
                    val centerX = (initialCropRect.left + initialCropRect.right) / 2
                    cropRect.left = centerX - newWidth / 2
                    cropRect.right = centerX + newWidth / 2
                }

                newBottom = min(maxY, max(newBottom, cropRect.top + minCropSize))
                cropRect.bottom = newBottom
            }

            TouchMode.RESIZE_LEFT -> {
                var newLeft = initialCropRect.left + dx

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, initialCropRect.right - newLeft)
                    val newHeight = newWidth / ratio
                    val centerY = (initialCropRect.top + initialCropRect.bottom) / 2
                    cropRect.top = centerY - newHeight / 2
                    cropRect.bottom = centerY + newHeight / 2
                }

                newLeft = max(minX, min(newLeft, cropRect.right - minCropSize))
                cropRect.left = newLeft
            }

            TouchMode.RESIZE_RIGHT -> {
                var newRight = initialCropRect.right + dx

                if (currentAspectRatio != AspectRatio.FREE) {
                    val ratio = currentAspectRatio.ratio
                    val newWidth = max(minCropSize, newRight - initialCropRect.left)
                    val newHeight = newWidth / ratio
                    val centerY = (initialCropRect.top + initialCropRect.bottom) / 2
                    cropRect.top = centerY - newHeight / 2
                    cropRect.bottom = centerY + newHeight / 2
                }

                newRight = min(maxX, max(newRight, cropRect.left + minCropSize))
                cropRect.right = newRight
            }

            TouchMode.NONE -> {}
        }
    }
}
