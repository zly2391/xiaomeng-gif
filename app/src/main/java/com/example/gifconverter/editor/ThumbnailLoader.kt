package com.example.gifconverter.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import com.example.gifconverter.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 显示列表条目：引用缓存中的 Bitmap（不拥有所有权，绝不直接 recycle）。 */
data class ThumbnailInfo(val timeMs: Long, val bitmap: Bitmap)

/**
 * 缩略图加载/解码/缓存发布（自 TimelineView 迁出，阶段3）。
 * TimelineView 只持有本类引用做绘制与手势，加载状态机在此：
 *
 * - 分档缓存命中立即发布，缺失部分可见区优先解码、每 8 张或
 *   100ms 增量发布一批，打开编辑页不再空白等待；
 * - 所有权：解码批次经 handler 投递主线程，轮次仍有效才入缓存
 *   （缓存为唯一所有者），过期批次直接回收；显示列表只引用；
 * - 解码串行化：Mutex 保证至多一个 Retriever，上一轮在帧边界
 *   检查轮次退出，新一轮至多等一帧；
 * - 字节预算 [THUMBNAIL_CACHE_BUDGET_BYTES] 与目标盒档位不变；
 * - 缓存淘汰后远区不补解的修复：播放头进入无图区域且无加载
 *   任务时经 [maybeRefill] 按最近一次参数补解（见
 *   shouldRefillThumbnails 的防重复触发判定）。
 */
class ThumbnailLoader(
    private val context: Context,
    private val handler: Handler,
    private val onDisplayChanged: () -> Unit
) {
    // 日志统一走 Logger（阶段6，不再直用 android.util.Log）
    private val logger = Logger.getInstance(context)

    // 显示列表：当前档缓存条目（timeMs 升序），只引用不拥有
    private val displayList = mutableListOf<ThumbnailInfo>()
    val thumbnails: List<ThumbnailInfo> get() = displayList

    private val thumbnailCache = ThumbnailTierCache<Bitmap>(
        maxTotalEntries = 800,
        maxTotalBytes = THUMBNAIL_CACHE_BUDGET_BYTES,
        sizeOf = { bitmap ->
            runCatching { bitmap.allocationByteCount.toLong() }
                .getOrDefault(bitmap.width.toLong() * bitmap.height * 4L)
        }
    ) { bitmap ->
        runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
    }

    var currentTierIntervalMs = 0L
        private set
    // 当前解码目标盒：布局变化换盒时清缓存重解，避免新旧清晰度混排
    private var currentTargetBoxPx = 0
    // 加载轮次：新一轮/换视频/detach 时递增，过期批次发布时回收不入缓存。
    // IO 解码线程读、主线程写，必须 @Volatile 保证可见性。
    @Volatile
    private var thumbnailGeneration = 0
    private val thumbnailDecodeMutex = Mutex()
    private var thumbnailLoadingJob: Job? = null
    private var thumbnailScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // 最近一次 load 参数：maybeRefill 补解时复用
    private data class LoadParams(
        val uri: Uri,
        val videoDurationMs: Long,
        val pixelsPerMs: Float,
        val segmentHeightPx: Float,
        val density: Float,
        val halfWindowMs: Long
    )

    private var lastParams: LoadParams? = null
    // 上次补解尝试的中心源时间：解码失败的区域不反复触发，
    // 中心移动超过一个采样间隔后才允许再次尝试
    private var lastRefillCenterMs = Long.MIN_VALUE

    /** 当前缩放档采样间隔（张数上限随目标盒/字节预算变化）。 */
    fun currentIntervalMs(
        pixelsPerMs: Float,
        videoDurationMs: Long,
        segmentHeightPx: Float,
        density: Float
    ): Long {
        val targetBoxPx = thumbnailTargetBoxPx(segmentHeightPx, density)
        return thumbnailIntervalMs(
            pixelsPerMs, videoDurationMs, thumbnailMaxCount(targetBoxPx)
        )
    }

    /** 换视频：缓存全部失效回收，过期解码批次靠轮次作废。 */
    fun onVideoChanged() {
        thumbnailGeneration++
        thumbnailLoadingJob?.cancel()
        thumbnailCache.clear()
        displayList.clear()
        currentTierIntervalMs = 0L
        lastParams = null
        lastRefillCenterMs = Long.MIN_VALUE
    }

    /**
     * 布局后目标盒换档时清旧图，返回 true 表示调用方应重新 load；
     * 首次布局（盒未定）不算换档。
     */
    fun onTargetBoxChanged(segmentHeightPx: Float, density: Float): Boolean {
        val newBox = thumbnailTargetBoxPx(segmentHeightPx, density)
        if (currentTargetBoxPx == 0 || newBox == currentTargetBoxPx) return false
        thumbnailCache.clear()
        displayList.clear()
        currentTierIntervalMs = 0L
        return true
    }

    fun attach() {
        if (!thumbnailScope.isActive) {
            thumbnailScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        }
    }

    fun detach() {
        // 轮次作废：已投递未执行的批次在主线程回收，不入缓存；
        // 缓存内 Bitmap 全部回收，显示列表只清引用
        thumbnailGeneration++
        thumbnailLoadingJob?.cancel()
        thumbnailLoadingJob = null
        thumbnailCache.clear()
        displayList.clear()
        currentTierIntervalMs = 0L
        lastRefillCenterMs = Long.MIN_VALUE
        thumbnailScope.cancel()
    }

    /**
     * 加载当前档缩略图：缓存命中立即发布，缺失部分以
     * [centerSourceMs] 为可见区中心优先解码。首轮中心由调用方
     * 传恢复位置对应的源时间，不再恒为 0。
     */
    fun load(
        uri: Uri,
        videoDurationMs: Long,
        pixelsPerMs: Float,
        segmentHeightPx: Float,
        density: Float,
        centerSourceMs: Long,
        halfWindowMs: Long
    ) {
        attach()
        lastParams = LoadParams(
            uri, videoDurationMs, pixelsPerMs, segmentHeightPx, density, halfWindowMs
        )
        val generation = ++thumbnailGeneration
        val targetBoxPx = thumbnailTargetBoxPx(segmentHeightPx, density)
        currentTargetBoxPx = targetBoxPx
        val maxCount = thumbnailMaxCount(targetBoxPx)
        val interval = thumbnailIntervalMs(pixelsPerMs, videoDurationMs, maxCount)
        currentTierIntervalMs = interval
        thumbnailCache.touchTier(interval)

        publishDisplayList(interval)

        val allTimes = thumbnailSampleTimes(videoDurationMs, interval)
        val missing = allTimes.filter { !thumbnailCache.contains(interval, it) }
        val hitCount = allTimes.size - missing.size
        logger.i(
            "TimelineView",
            "缩略图加载: 档位=${interval}ms 总=${allTimes.size} 缓存命中=$hitCount 待解=${missing.size} " +
                "目标盒=${targetBoxPx}px 张数上限=$maxCount " +
                "缓存=${thumbnailCache.totalEntries}张/${thumbnailCache.totalBytes / 1024}KB" +
                "（预算=${THUMBNAIL_CACHE_BUDGET_BYTES / 1024 / 1024}MB）"
        )
        if (missing.isEmpty()) return

        val ordered = visibleFirstOrder(
            missing, centerSourceMs - halfWindowMs, centerSourceMs + halfWindowMs
        )
        val loadStartElapsed = SystemClock.elapsedRealtime()

        thumbnailLoadingJob?.cancel()
        thumbnailLoadingJob = thumbnailScope.launch {
            try {
                thumbnailDecodeMutex.withLock {
                    if (generation != thumbnailGeneration) return@withLock
                    withContext(Dispatchers.IO) {
                        decodeThumbnails(
                            uri, interval, ordered, generation,
                            loadStartElapsed, targetBoxPx
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e("TimelineView", "缩略图加载失败", e)
            }
        }
    }

    /**
     * 播放头进入无图区域时补解：字节预算淘汰的是离可见区最远的
     * 档尾条目，之后滚动/播放到该区域旧代码永不补解、整段空白。
     * 判定见 [shouldRefillThumbnails]，触发后以当前中心为可见区
     * 中心按最近参数重新 load（缓存命中部分零等待）。
     */
    fun maybeRefill(centerSourceMs: Long) {
        val params = lastParams ?: return
        val interval = currentTierIntervalMs
        if (interval <= 0L) return
        val nearest = findThumbnail(centerSourceMs)
        val nearestDistance = nearest?.let {
            kotlin.math.abs(it.timeMs - centerSourceMs)
        }
        if (!shouldRefillThumbnails(
                nearestDistanceMs = nearestDistance,
                intervalMs = interval,
                jobActive = thumbnailLoadingJob?.isActive == true,
                centerMs = centerSourceMs,
                lastAttemptCenterMs = lastRefillCenterMs
            )
        ) {
            return
        }
        lastRefillCenterMs = centerSourceMs
        logger.i("TimelineView", "缩略图补解: 中心=${centerSourceMs}ms 档位=${interval}ms")
        load(
            params.uri, params.videoDurationMs, params.pixelsPerMs,
            params.segmentHeightPx, params.density,
            centerSourceMs, params.halfWindowMs
        )
    }

    /** IO 线程解码循环：批次投递主线程发布，轮次过期在帧边界退出。 */
    private fun decodeThumbnails(
        uri: Uri,
        interval: Long,
        orderedTimes: List<Long>,
        generation: Int,
        loadStartElapsed: Long,
        targetBoxPx: Int
    ) {
        val retriever = MediaMetadataRetriever()
        val batch = mutableListOf<Pair<Long, Bitmap>>()
        var batchStartElapsed = SystemClock.elapsedRealtime()
        var decoded = 0
        var firstBatchLogged = false
        try {
            retriever.setDataSource(context, uri)
            val rotation = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
            )
            for (timeMs in orderedTimes) {
                if (generation != thumbnailGeneration) break
                val bitmap = decodeThumbnailFrame(retriever, timeMs, targetBoxPx)
                if (bitmap != null) {
                    if (decoded == 0) {
                        logger.i(
                            "TimelineView",
                            "缩略图首帧: ${bitmap.width}x${bitmap.height} 旋转元数据=$rotation " +
                                "scaled=${Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1}"
                        )
                    }
                    batch.add(timeMs to bitmap)
                    decoded++
                }
                val now = SystemClock.elapsedRealtime()
                if (batch.size >= THUMBNAIL_BATCH_SIZE ||
                    (batch.isNotEmpty() && now - batchStartElapsed >= THUMBNAIL_BATCH_INTERVAL_MS)
                ) {
                    postThumbnailBatch(interval, batch.toList(), generation)
                    batch.clear()
                    batchStartElapsed = now
                    if (!firstBatchLogged) {
                        firstBatchLogged = true
                        logger.i(
                            "TimelineView",
                            "缩略图首批发布: 距加载开始 ${now - loadStartElapsed}ms"
                        )
                    }
                }
            }
            if (batch.isNotEmpty()) {
                postThumbnailBatch(interval, batch.toList(), generation)
                batch.clear()
            }
            logger.i(
                "TimelineView",
                "缩略图加载完成: 解码=$decoded 张 耗时=${SystemClock.elapsedRealtime() - loadStartElapsed}ms " +
                    "轮次有效=${generation == thumbnailGeneration}"
            )
        } catch (e: Exception) {
            batch.forEach { runCatching { if (!it.second.isRecycled) it.second.recycle() } }
            batch.clear()
            throw e
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** 批次投递主线程：轮次有效入缓存并刷新显示，过期直接回收。 */
    private fun postThumbnailBatch(
        interval: Long,
        batch: List<Pair<Long, Bitmap>>,
        generation: Int
    ) {
        handler.post {
            if (generation != thumbnailGeneration) {
                batch.forEach {
                    runCatching { if (!it.second.isRecycled) it.second.recycle() }
                }
                return@post
            }
            for ((timeMs, bitmap) in batch) {
                thumbnailCache.put(interval, timeMs, bitmap)
            }
            logger.i(
                "TimelineView",
                "缩略图批次入缓存: +${batch.size}张 缓存=${thumbnailCache.totalEntries}张/" +
                    "${thumbnailCache.totalBytes / 1024}KB"
            )
            if (interval == currentTierIntervalMs) {
                publishDisplayList(interval)
            }
        }
    }

    /** 显示列表 = 当前档缓存条目（时刻升序），只引用不拥有。 */
    private fun publishDisplayList(interval: Long) {
        displayList.clear()
        for ((timeMs, bitmap) in thumbnailCache.entries(interval)) {
            displayList.add(ThumbnailInfo(timeMs, bitmap))
        }
        onDisplayChanged()
    }

    /**
     * 单帧解码：API 27+ getScaledFrameAtTime 直接解目标盒大小
     * （fit 保宽高比）。API 23-26 平台无缩放帧 API（该 API 27
     * 才加入），只能全分辨率解码后立即缩到目标盒——瞬时内存
     * 无法避免，但 OOM 只丢这一帧不崩编辑页（旧代码 OOM 是
     * Error 不被 catch，会穿透崩溃）。
     */
    private fun decodeThumbnailFrame(
        retriever: MediaMetadataRetriever,
        timeMs: Long,
        targetBoxPx: Int
    ): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetBoxPx,
                    targetBoxPx
                )
            } else {
                val bitmap = retriever.getFrameAtTime(
                    timeMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: return null
                val (targetWidth, targetHeight) = scaledThumbnailSize(
                    bitmap.width, bitmap.height, targetBoxPx
                )
                val scaled = Bitmap.createScaledBitmap(
                    bitmap, targetWidth, targetHeight, true
                )
                if (scaled !== bitmap) bitmap.recycle()
                scaled
            }
        } catch (e: OutOfMemoryError) {
            logger.w("TimelineView", "缩略图解码 OOM，跳过 ${timeMs}ms 帧", e)
            null
        }
    }

    /**
     * 最近邻查找：thumbnails 按 timeMs 升序，二分找插入点后
     * 比较相邻两张取更近者。
     */
    fun findThumbnail(timeMs: Long): ThumbnailInfo? {
        if (displayList.isEmpty()) return null
        var lo = 0
        var hi = displayList.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midTime = displayList[mid].timeMs
            when {
                midTime < timeMs -> lo = mid + 1
                midTime > timeMs -> hi = mid - 1
                else -> return displayList[mid]
            }
        }
        val after = displayList.getOrNull(lo)
        val before = displayList.getOrNull(lo - 1)
        return when {
            before == null -> after
            after == null -> before
            timeMs - before.timeMs <= after.timeMs - timeMs -> before
            else -> after
        }
    }

    private companion object {
        const val THUMBNAIL_BATCH_SIZE = 8
        const val THUMBNAIL_BATCH_INTERVAL_MS = 100L
    }
}
