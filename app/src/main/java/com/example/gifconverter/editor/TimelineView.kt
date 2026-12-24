package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import java.util.Locale

class TimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface OnTimelineChangeListener {
        fun onTimelineScroll(positionMs: Float)
        fun onSegmentClick(segment: VideoSegment)
        fun onEmptyAreaClick(positionMs: Float)
        fun onDraggingStart()
        fun onDraggingEnd()
    }

    private var listener: OnTimelineChangeListener? = null

    fun setOnTimelineChangeListener(listener: OnTimelineChangeListener?) {
        this.listener = listener
    }

    private var videoUri: Uri? = null
    private var videoDurationMs: Long = 0L

    private var pixelsPerMs = 0.1f
    private val minPixelsPerMs = 0.005f
    private val maxPixelsPerMs = 2.0f
    private val playheadWidth = 3f
    private val playheadHandleSize = 20f

    private var lastTouchDistance = 0f
    private var isPinching = false

    private val backgroundPaint = Paint().apply {
        color = 0xFF1A1A1A.toInt()
        style = Paint.Style.FILL
    }

    private val trackPaint = Paint().apply {
        color = 0xFF2A2A2A.toInt()
        style = Paint.Style.FILL
    }

    private val playheadPaint = Paint().apply {
        color = 0xFFFF5722.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val playheadHandlePaint = Paint().apply {
        color = 0xFFFF5722.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val borderPaint = Paint().apply {
        color = 0xFF4A4A4A.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val timeTextPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 12f
        isAntiAlias = true
    }

    private val segmentPaint = Paint().apply {
        color = 0xFF4A90D9.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val selectedSegmentPaint = Paint().apply {
        color = 0xFF5DADE2.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val segmentBorderPaint = Paint().apply {
        color = 0xFF2C3E50.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }

    // 预分配RectF对象，避免在onDraw中重复创建（性能优化）
    private val segmentRectF = RectF()

    private var currentPositionMs: Float = 0f
    private var isDraggingTimeline = false
    private var draggingMoved = false
    private var lastTouchX = 0f
    private var lastTouchPositionMs = 0f
    private val playheadRect = RectF()
    
    private var lastDragTime = 0L
    private val dragDebounceMs = 16L
    private var pendingPositionMs: Float? = null

    private val segments = mutableListOf<VideoSegment>()
    private var selectedSegmentId: Long = -1
    
    // 长按检测相关
    private val handler = Handler(Looper.getMainLooper())
    private var pendingLongPressSegment: VideoSegment? = null
    private var isLongPressDetected = false
    private val longPressTimeoutMs = 300L
    private var longPressInitialX = 0f
    private var longPressInitialY = 0f
    private val longPressSlop = 10f
    
    private val longPressRunnable = Runnable {
        pendingLongPressSegment?.let { segment ->
            isLongPressDetected = true
            selectedSegmentId = segment.id
            invalidate()
            listener?.onSegmentClick(segment)
        }
    }

    private val thumbnails = mutableListOf<ThumbnailInfo>()
    // thumbnails 按 timeMs 升序（加载时顺序解码），查找用二分最近邻
    private val selectedOverlayPaint = Paint().apply {
        color = 0x405DADE2
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val thumbnailPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }

    // 拖动播放头时右下角浮层预览
    private val previewBubblePaint = Paint().apply {
        color = 0xE6000000.toInt()
        isAntiAlias = true
    }
    private val previewBubbleBorderPaint = Paint().apply {
        color = 0xFF4FC3F7.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
        isAntiAlias = true
    }
    private val previewBubbleRect = RectF()
    private val previewDstRect = RectF()

    private data class ThumbnailInfo(val timeMs: Long, val bitmap: Bitmap)

    private var thumbnailLoadingJob: Job? = null
    // detach 时取消、attach 时重建（见 onAttachedToWindow），故为 var
    private var thumbnailScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // 双指缩放起始时的缩放值，用于判断是否需要重新加载缩略图
    private var pinchStartPixelsPerMs = 0f

    // 预分配绘制对象，避免在 onDraw 中反复创建
    private val minorTickPaint = Paint().apply {
        color = 0xFF3A3A3A.toInt()
        strokeWidth = 1f
    }
    private val thumbnailSrcRect = android.graphics.Rect()
    
    // 吸附阈值用像素制：按当前缩放换算成毫秒，各缩放档手感一致
    private val snapThresholdPx = 24f * resources.displayMetrics.density

    // 缩略图总数量上限：超长视频降低采样密度，避免 OOM 与加载卡顿
    private val MAX_THUMBNAIL_COUNT = 400L

    // 片段按顺序拼接后的总时长，时间轴按合成顺序排布（复制粘贴的副本各占一段）
    private val compositionDurationMs: Long
        get() = segments.sumOf { it.endTime - it.startTime }.takeIf { it > 0L } ?: videoDurationMs

    /** 第 index 个片段在合成时间轴上的起点 */
    private fun compositionStartOf(index: Int): Long {
        var acc = 0L
        for (i in 0 until index.coerceAtMost(segments.size)) {
            acc += segments[i].endTime - segments[i].startTime
        }
        return acc
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        canvas.drawRect(0f, 0f, viewWidth, viewHeight, backgroundPaint)

        val trackTop = 20f
        val trackBottom = viewHeight - 10f

        val playheadX = viewWidth / 2

        val totalWidth = compositionDurationMs * pixelsPerMs
        val scrollOffset = playheadX - currentPositionMs * pixelsPerMs

        drawTimeAxis(canvas, scrollOffset, totalWidth, trackTop, viewHeight)

        segments.forEachIndexed { index, segment ->
            // 片段按顺序首尾相接排布，宽度等于自身时长，粘贴的副本自然排在后面
            val compStart = compositionStartOf(index)
            val duration = segment.endTime - segment.startTime
            val segmentLeft = compStart * pixelsPerMs + scrollOffset
            val segmentRight = (compStart + duration) * pixelsPerMs + scrollOffset
            val segmentTop = trackTop + 5
            val segmentBottom = trackBottom - 20

            if (segmentRight > 0 && segmentLeft < viewWidth) {
                // 使用预分配的RectF对象，避免在绘制时分配内存
                segmentRectF.set(segmentLeft, segmentTop, segmentRight, segmentBottom)

                // 先画片段底色、再画缩略图，避免不透明填充盖住缩略图
                val paint = if (segment.id == selectedSegmentId) selectedSegmentPaint else segmentPaint
                canvas.drawRoundRect(segmentRectF, 4f, 4f, paint)
                if (pixelsPerMs > 0.1f) {
                    drawThumbnailsForSegment(
                        canvas, segment, segmentLeft, segmentRight,
                        segmentTop, segmentBottom, viewWidth
                    )
                }
                if (segment.id == selectedSegmentId) {
                    canvas.drawRoundRect(segmentRectF, 4f, 4f, selectedOverlayPaint)
                }
                canvas.drawRoundRect(segmentRectF, 4f, 4f, segmentBorderPaint)
            }
        }

        canvas.drawRect(0f, trackTop, viewWidth, trackBottom, borderPaint)

        canvas.drawRect(playheadX - playheadWidth / 2, trackTop, playheadX + playheadWidth / 2, trackBottom, playheadPaint)

        canvas.drawCircle(playheadX, trackTop + playheadHandleSize / 2, playheadHandleSize / 2, playheadHandlePaint)

        canvas.drawCircle(playheadX, trackBottom - playheadHandleSize / 2, playheadHandleSize / 2, playheadHandlePaint)

        if (isDraggingTimeline && draggingMoved) {
            drawDragPreview(canvas, viewWidth, viewHeight)
        }
    }

    /** 拖动过程中在右下角显示播放头附近的缩略图，弥补 seek 跟手性不足 */
    private fun drawDragPreview(canvas: Canvas, viewWidth: Float, viewHeight: Float) {
        val sourceMs = compositionToSourceMs(currentPositionMs.toLong())
        val thumbnail = findThumbnail(sourceMs) ?: return
        val bitmap = thumbnail.bitmap
        if (bitmap.isRecycled) return

        val density = resources.displayMetrics.density
        val maxWidth = 120f * density
        val maxHeight = 68f * density
        val scale = minOf(maxWidth / bitmap.width, maxHeight / bitmap.height)
        val drawWidth = bitmap.width * scale
        val drawHeight = bitmap.height * scale

        val margin = 8f * density
        val padding = 3f * density
        val right = viewWidth - margin
        val bottom = viewHeight - margin
        val left = right - drawWidth
        val top = bottom - drawHeight

        previewBubbleRect.set(left - padding, top - padding, right + padding, bottom + padding)
        canvas.drawRoundRect(previewBubbleRect, 6f * density, 6f * density, previewBubblePaint)
        canvas.drawRoundRect(previewBubbleRect, 6f * density, 6f * density, previewBubbleBorderPaint)

        thumbnailSrcRect.set(0, 0, bitmap.width, bitmap.height)
        previewDstRect.set(left, top, right, bottom)
        canvas.drawBitmap(bitmap, thumbnailSrcRect, previewDstRect, thumbnailPaint)
    }

    /** 合成时间 → 源视频时间（拖动浮层按源时间取缩略图） */
    private fun compositionToSourceMs(compositionMs: Long): Long {
        var acc = 0L
        for (segment in segments) {
            val length = segment.endTime - segment.startTime
            if (compositionMs < acc + length) {
                return segment.startTime + (compositionMs - acc)
            }
            acc += length
        }
        return segments.lastOrNull()?.endTime ?: 0L
    }

    private fun drawThumbnailsForSegment(
        canvas: Canvas, segment: VideoSegment, left: Float, right: Float,
        top: Float, bottom: Float, viewWidth: Float
    ) {
        val segmentDuration = segment.endTime - segment.startTime
        val thumbnailCount = ((right - left) / 50f).toInt().coerceAtLeast(1)
        val slotWidth = (right - left) / thumbnailCount
        if (slotWidth <= 0f) return
        // 只绘制与可见区相交的槽位，避免大缩放下每帧数千次 drawBitmap
        val firstVisible = kotlin.math.floor((0f - left) / slotWidth).toInt()
            .coerceIn(0, thumbnailCount - 1)
        val lastVisible = kotlin.math.ceil((viewWidth - left) / slotWidth).toInt()
            .coerceIn(0, thumbnailCount - 1)

        for (i in firstVisible..lastVisible) {
            val thumbnailTime = segment.startTime + (segmentDuration * i / thumbnailCount)
            val thumbnail = findThumbnail(thumbnailTime)

            if (thumbnail != null && !thumbnail.bitmap.isRecycled) {
                val thumbLeft = left + (right - left) * i / thumbnailCount
                val thumbRight = thumbLeft + (right - left) / thumbnailCount
                val thumbWidth = thumbRight - thumbLeft
                val thumbHeight = bottom - top

                thumbnailSrcRect.set(0, 0, thumbnail.bitmap.width, thumbnail.bitmap.height)
                val dstRect = RectF(thumbLeft, top, thumbRight.coerceAtMost(right), bottom)
                canvas.drawBitmap(thumbnail.bitmap, thumbnailSrcRect, dstRect, thumbnailPaint)
            }
        }
    }

    private fun drawTimeAxis(canvas: Canvas, scrollOffset: Float, totalWidth: Float, trackTop: Float, viewHeight: Float) {
        val startMs = (-scrollOffset / pixelsPerMs).toLong()
        val endMs = ((width - scrollOffset) / pixelsPerMs).toLong()

        val stepMs = if (pixelsPerMs < 0.02f) {
            5000L
        } else if (pixelsPerMs < 0.05f) {
            2000L
        } else if (pixelsPerMs < 0.1f) {
            1000L
        } else {
            500L
        }

        val minorStepMs = stepMs / 5

        var currentMs = ((startMs / minorStepMs) * minorStepMs) - minorStepMs
        if (currentMs < 0) currentMs = 0

        while (currentMs <= endMs && currentMs <= compositionDurationMs) {
            val x = currentMs * pixelsPerMs + scrollOffset
            if (x >= 0 && x <= width) {
                if (currentMs % stepMs == 0L) {
                    canvas.drawLine(x, trackTop - 15, x, trackTop, borderPaint)
                    val timeStr = formatTime(currentMs)
                    canvas.drawText(timeStr, x - 15, trackTop - 20, timeTextPaint)
                } else if (pixelsPerMs > 0.05f) {
                    canvas.drawLine(x, trackTop - 8, x, trackTop, minorTickPaint)
                }
            }
            currentMs += minorStepMs
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        val millis = (ms % 1000) / 100
        return if (minutes > 0) {
            String.format(Locale.US, "%02d:%02d.%0d", minutes, seconds, millis)
        } else {
            String.format(Locale.US, "%02d.%01d", seconds, millis)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_DOWN -> {
                if (!isPinching) {
                    val clickedSegment = findSegmentAtPosition(event.x, event.y)
                    if (clickedSegment != null) {
                        // 开始长按检测
                        pendingLongPressSegment = clickedSegment
                        longPressInitialX = event.x
                        longPressInitialY = event.y
                        isLongPressDetected = false
                        handler.postDelayed(longPressRunnable, longPressTimeoutMs)
                        return true
                    }

                    if (event.x >= 0 && event.x < width) {
                        isDraggingTimeline = true
                        draggingMoved = false
                        lastTouchX = event.x
                        lastTouchPositionMs = currentPositionMs
                        parent.requestDisallowInterceptTouchEvent(true)
                        listener?.onDraggingStart()
                        return true
                    }
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    isPinching = true
                    isDraggingTimeline = false
                    cancelPendingLongPress()
                    listener?.onDraggingEnd()
                    lastTouchDistance = getTouchDistance(event)
                    pinchStartPixelsPerMs = pixelsPerMs
                }
            }

            MotionEvent.ACTION_MOVE -> {
                // 检查是否移动超过了长按判定距离
                if (pendingLongPressSegment != null && !isLongPressDetected) {
                    val dx = event.x - longPressInitialX
                    val dy = event.y - longPressInitialY
                    if (abs(dx) > longPressSlop || abs(dy) > longPressSlop) {
                        cancelPendingLongPress()
                        // 取消长按后，切换到拖动模式
                        isDraggingTimeline = true
                        lastTouchX = event.x
                        lastTouchPositionMs = currentPositionMs
                        parent.requestDisallowInterceptTouchEvent(true)
                        listener?.onDraggingStart()
                    }
                }
                
                if (isDraggingTimeline) {
                    // 记录是否真的拖动过，用于区分“轻点定位”和“拖动滚动”
                    if (abs(event.x - lastTouchX) > 3f) {
                        draggingMoved = true
                    }
                    val deltaX = event.x - lastTouchX
                    var targetMs = (lastTouchPositionMs - deltaX / pixelsPerMs).toLong()
                        .coerceIn(0L, compositionDurationMs)
                    
                    targetMs = snapToSegmentBoundary(targetMs)
                    
                    currentPositionMs = targetMs.toFloat()
                    
                    val now = System.currentTimeMillis()
                    if (now - lastDragTime >= dragDebounceMs) {
                        listener?.onTimelineScroll(currentPositionMs)
                        invalidate()
                        lastDragTime = now
                    } else {
                        pendingPositionMs = currentPositionMs
                    }
                    return true
                }

                if (isPinching && event.pointerCount == 2) {
                    val currentDistance = getTouchDistance(event)
                    val scaleFactor = currentDistance / lastTouchDistance

                    val centerPosition = currentPositionMs

                    pixelsPerMs = (pixelsPerMs * scaleFactor).coerceIn(minPixelsPerMs, maxPixelsPerMs)

                    currentPositionMs = centerPosition
                    lastTouchDistance = currentDistance
                    invalidate()
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount < 2) {
                    isPinching = false
                    // 缩放幅度较大时重新加载缩略图，保证画面清晰度
                    if (abs(pixelsPerMs - pinchStartPixelsPerMs) / pinchStartPixelsPerMs.coerceAtLeast(0.001f) > 0.2f) {
                        loadThumbnails()
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 先取走长按状态：轻点（未触发长按）也要能选中片段
                val clickedSegment = pendingLongPressSegment
                val wasLongPress = isLongPressDetected
                cancelPendingLongPress()
                isLongPressDetected = false

                if (!isDraggingTimeline && clickedSegment != null && !wasLongPress &&
                    event.action == MotionEvent.ACTION_UP
                ) {
                    // 轻点片段：定位到点击位置并回调选中
                    val tapMs = (currentPositionMs + (event.x - width / 2) / pixelsPerMs)
                        .coerceIn(0f, compositionDurationMs.toFloat())
                    currentPositionMs = tapMs
                    invalidate()
                    listener?.onTimelineScroll(tapMs)
                    listener?.onSegmentClick(clickedSegment)
                } else if (isDraggingTimeline) {
                    if (!draggingMoved) {
                        // 空白区域轻点：定位到点击位置
                        val tapMs = (currentPositionMs + (event.x - width / 2) / pixelsPerMs)
                            .coerceIn(0f, compositionDurationMs.toFloat())
                        currentPositionMs = tapMs
                        invalidate()
                        listener?.onTimelineScroll(tapMs)
                        listener?.onEmptyAreaClick(tapMs)
                    }
                    pendingPositionMs?.let {
                        listener?.onTimelineScroll(it)
                        invalidate()
                        pendingPositionMs = null
                    }
                    listener?.onDraggingEnd()
                }
                isDraggingTimeline = false
                isPinching = false
                draggingMoved = false
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
    
    private fun cancelPendingLongPress() {
        handler.removeCallbacks(longPressRunnable)
        pendingLongPressSegment = null
    }
    
    private fun snapToSegmentBoundary(positionMs: Long): Long {
        var best = positionMs
        val thresholdMs = (snapThresholdPx / pixelsPerMs).toLong().coerceAtLeast(1L)
        var bestDelta = thresholdMs + 1L
        for (i in segments.indices) {
            val compStart = compositionStartOf(i)
            val compEnd = compStart + (segments[i].endTime - segments[i].startTime)
            val dStart = abs(positionMs - compStart)
            if (dStart < bestDelta) {
                bestDelta = dStart
                best = compStart
            }
            val dEnd = abs(positionMs - compEnd)
            if (dEnd < bestDelta) {
                bestDelta = dEnd
                best = compEnd
            }
        }
        return best
    }

    private fun getTouchDistance(event: MotionEvent): Float {
        val x1 = event.getX(0)
        val y1 = event.getY(0)
        val x2 = event.getX(1)
        val y2 = event.getY(1)
        val dx = x2 - x1
        val dy = y2 - y1
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun findSegmentAtPosition(x: Float, y: Float): VideoSegment? {
        val viewWidth = width.toFloat()
        val playheadX = viewWidth / 2
        val scrollOffset = playheadX - currentPositionMs * pixelsPerMs

        val viewHeight = height.toFloat()
        val trackTop = 20f
        val trackBottom = viewHeight - 10f
        val segmentTop = trackTop + 5
        val segmentBottom = trackBottom - 20

        if (y < segmentTop || y > segmentBottom) {
            return null
        }

        // 与绘制一致：片段按顺序首尾相接，按合成坐标判断命中
        for (i in segments.indices) {
            val segment = segments[i]
            val compStart = compositionStartOf(i)
            val duration = segment.endTime - segment.startTime
            val segmentLeft = compStart * pixelsPerMs + scrollOffset
            val segmentRight = (compStart + duration) * pixelsPerMs + scrollOffset

            if (x >= segmentLeft && x <= segmentRight) {
                return segment
            }
        }
        return null
    }

    fun setVideoUri(uri: Uri, durationMs: Long) {
        videoUri = uri
        videoDurationMs = durationMs
        currentPositionMs = 0f
        // 切换视频时先释放旧缩略图，避免内存泄漏
        releaseThumbnails()
        loadThumbnails()
        invalidate()
    }

    private fun loadThumbnails() {
        val uri = videoUri ?: return
        // scope 已被 detach 取消时重建，避免 launch 到已取消的 scope 永不执行
        if (!thumbnailScope.isActive) {
            thumbnailScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
        val previousJob = thumbnailLoadingJob
        previousJob?.cancel()
        thumbnailLoadingJob = thumbnailScope.launch {
            try {
                // 串行化：等上一轮解码真正结束再开新 Retriever，
                // getFrameAtTime 不可取消，避免双 Retriever 并发解码
                previousJob?.join()
                // 解码缩略图耗时较长，全部放到 IO 线程，避免阻塞主线程导致卡顿/ANR
                val thumbnailList = withContext(Dispatchers.IO) {
                    val list = mutableListOf<ThumbnailInfo>()
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)

                        var thumbnailInterval = if (pixelsPerMs > 0.2f) 1000L
                                               else if (pixelsPerMs > 0.1f) 2000L
                                               else 5000L
                        // 超长视频限制缩略图总数，避免占用过多内存
                        if (videoDurationMs / thumbnailInterval > MAX_THUMBNAIL_COUNT) {
                            thumbnailInterval = (videoDurationMs / MAX_THUMBNAIL_COUNT).coerceAtLeast(1000L)
                        }

                        var timeMs = 0L
                        while (timeMs < videoDurationMs && isActive) {
                            val bitmap = retriever.getFrameAtTime(
                                timeMs * 1000,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                            )
                            if (bitmap != null && !isActive) {
                                // 解码期间被取消：回收刚解码的位图，不入列表
                                bitmap.recycle()
                                break
                            }
                            if (bitmap != null) {
                                // 按比例缩放并适度提高分辨率，拖动浮层放大后不至于太糊
                                val targetWidth = 64
                                val targetHeight = (targetWidth.toFloat() * bitmap.height / bitmap.width)
                                    .toInt().coerceIn(28, 60)
                                val scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                                list.add(ThumbnailInfo(timeMs, scaledBitmap))
                                if (scaledBitmap != bitmap) {
                                    bitmap.recycle()
                                }
                            }
                            timeMs += thumbnailInterval
                        }
                    } catch (e: CancellationException) {
                        list.forEach { runCatching { it.bitmap.recycle() } }
                        throw e
                    } catch (e: Exception) {
                        list.forEach { runCatching { it.bitmap.recycle() } }
                        throw e
                    } finally {
                        retriever.release()
                    }
                    // withContext 被取消时会丢弃返回值，须在返回前自行回收
                    if (!isActive) {
                        list.forEach { runCatching { it.bitmap.recycle() } }
                        emptyList()
                    } else {
                        list
                    }
                }

                if (!isActive) {
                    // 任务已取消，回收已解码的位图
                    thumbnailList.forEach { runCatching { it.bitmap.recycle() } }
                    return@launch
                }
                releaseThumbnails()
                thumbnails.addAll(thumbnailList)
                invalidate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("TimelineView", "缩略图加载失败", e)
            }
        }
    }

    fun setCurrentPosition(positionMs: Long) {
        currentPositionMs = positionMs.toFloat()
        invalidate()
    }

    fun setSegments(newSegments: List<VideoSegment>, selectedId: Long) {
        segments.clear()
        segments.addAll(newSegments)
        selectedSegmentId = selectedId
        invalidate()
    }

    fun getSegments(): List<VideoSegment> = segments.toList()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!thumbnailScope.isActive) {
            thumbnailScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
        // detach 时已释放缩略图，重新 attach 后补加载
        if (videoUri != null && thumbnails.isEmpty()) {
            loadThumbnails()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        releaseThumbnails()
        thumbnailLoadingJob?.cancel()
        thumbnailLoadingJob = null
        thumbnailScope.cancel()
        handler.removeCallbacks(longPressRunnable)
    }

    private fun releaseThumbnails() {
        for (thumbnail in thumbnails) {
            try {
                if (!thumbnail.bitmap.isRecycled) {
                    thumbnail.bitmap.recycle()
                }
            } catch (e: Exception) {
            }
        }
        thumbnails.clear()
    }

    /**
     * 最近邻查找：采样间隔最长可达数秒，固定 ±500ms 容差会让多数槽位空白；
     * thumbnails 按 timeMs 升序，二分找插入点后比较相邻两张取更近者。
     */
    private fun findThumbnail(timeMs: Long): ThumbnailInfo? {
        if (thumbnails.isEmpty()) return null
        var lo = 0
        var hi = thumbnails.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midTime = thumbnails[mid].timeMs
            when {
                midTime < timeMs -> lo = mid + 1
                midTime > timeMs -> hi = mid - 1
                else -> return thumbnails[mid]
            }
        }
        val after = thumbnails.getOrNull(lo)
        val before = thumbnails.getOrNull(lo - 1)
        return when {
            before == null -> after
            after == null -> before
            timeMs - before.timeMs <= after.timeMs - timeMs -> before
            else -> after
        }
    }
}