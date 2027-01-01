package com.example.gifconverter.estimator

import android.content.Context
import android.net.Uri
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.ConversionResult
import com.example.gifconverter.converter.VideoConverter
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.exception.AppException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 抽样预估编排（阶段6下半自 MainActivity 迁出）：粗估即时显示、
 * 抽样真转样本推算、单条缓存（含源文件指纹键 G4）、抽样源副本。
 * UI 只经 [Callbacks] 回调，状态（缓存镜像/临时副本/序号）全在此，
 * MainActivity 只组装当前输入并转发按钮事件。
 */
internal class SampleEstimateController(
    context: Context,
    private val logger: Logger,
    private val videoConverter: VideoConverter,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks
) {
    private val appContext: Context = context.applicationContext

    interface Callbacks {
        fun showToast(message: String)
        fun setEstimateText(text: String)
        fun setEstimateRowVisible(visible: Boolean)
        /** 抽样中 UI：按钮文案切取消、转换/选片按钮禁用 */
        fun setEstimatingUi(estimating: Boolean)
        fun isConverting(): Boolean
        /** 当前输入的缓存键（完成时比对防过期 G32）；无选片返回 null */
        fun currentCacheKey(): String?
        /** 抽样状态变化（常亮开关 S11） */
        fun onEstimatingChanged()
        /** 过期/取消后按当前输入刷新显示 */
        fun refreshDisplay()
    }

    /** 一次预估的全部输入（Main 当前选片状态快照）。 */
    data class Inputs(
        val uri: Uri,
        val segments: List<TimeRange>,
        val ffmpegConfig: AppConfig.FFmpegConfig,
        val gifskiConfig: AppConfig.GifskiConfig,
        val textOverlay: TextOverlayConfig,
        val sourceFingerprint: String,
        val totalDurationMs: Long
    ) {
        fun cacheKey(): String = SampleEstimator.cacheKey(
            uri.toString(), segments, ffmpegConfig, gifskiConfig,
            textOverlay, sourceFingerprint
        )
    }

    var isEstimating = false
        private set
    private var estimateJob: Job? = null
    private val estimateCache = SampleEstimator.EstimateCache()
    // 刷新序号：参数/选片变化后旧的异步粗估结果不得覆盖新显示
    private var estimateGeneration = 0
    // 抽样用的源视频副本缓存（同一选片重复预估不重拷）
    private var estimateTempVideo: File? = null
    private var estimateTempVideoUri: String? = null
    // EstimateCache 内部字段私有，镜像最近一次抽样缓存供状态保存/回滚
    var mirrorKey: String? = null
        private set
    var mirrorBytes = 0L
        private set
    var mirrorExact = false
        private set

    private fun putEstimateCache(key: String, bytes: Long, exact: Boolean) {
        estimateCache.put(key, bytes, exact)
        mirrorKey = key
        mirrorBytes = bytes
        mirrorExact = exact
    }

    fun clearEstimateCache() {
        estimateCache.clear()
        mirrorKey = null
        mirrorBytes = 0L
        mirrorExact = false
    }

    /** 状态恢复/回滚：成套恢复缓存镜像并作废在途粗估。 */
    fun restoreMirror(key: String?, bytes: Long, exact: Boolean) {
        clearEstimateCache()
        if (key != null && bytes > 0L) {
            putEstimateCache(key, bytes, exact)
        }
        estimateGeneration++
    }

    /** 换选片/转换成功：清缓存、删抽样副本、作废在途粗估。 */
    fun resetForNewSelection() {
        clearEstimateCache()
        deleteEstimateTempVideo()
        estimateGeneration++
    }

    fun cached(key: String): Pair<Long, Boolean>? = estimateCache.get(key)

    fun cancel() {
        logger.i("MainActivity", "用户取消抽样预估")
        estimateJob?.cancel()
        videoConverter.cancelConversion()
    }

    private fun estimateLabel(
        bytes: Long,
        sampled: Boolean,
        exact: Boolean
    ): String = when {
        exact -> "预计 ${formatSize(bytes)}（整片样本，基本确切）"
        sampled -> "预计约 ${formatSize(bytes)}（抽样推算）"
        // 粗估已计快速/抖动/锐化/颗粒粗系数（未校准），文字等
        // 仍未计，明确标注（阶段6 S9）
        else -> "预计约 ${formatSize(bytes)}" +
            "（粗估，未计文字等影响，点「抽样预估」更准）"
    }

    /**
     * 刷新预估显示：有同键抽样缓存直接显示抽样结果，否则异步算粗估。
     * 参数/片段/选片/源文件指纹变化后键不符，旧结果不会再显示。
     */
    fun refresh(inputs: Inputs?) {
        if (inputs == null || inputs.segments.isEmpty()) {
            callbacks.setEstimateRowVisible(false)
            return
        }
        callbacks.setEstimateRowVisible(true)
        if (isEstimating) return
        val cached = estimateCache.get(inputs.cacheKey())
        if (cached != null) {
            callbacks.setEstimateText(
                estimateLabel(cached.first, sampled = true, exact = cached.second)
            )
            return
        }
        val generation = ++estimateGeneration
        callbacks.setEstimateText("正在估算大小…")
        scope.launch {
            val rough = withContext(Dispatchers.IO) {
                estimateGifSizeBlocking(
                    appContext, logger, inputs.uri, inputs.ffmpegConfig,
                    inputs.gifskiConfig, inputs.totalDurationMs
                )
            }
            if (generation == estimateGeneration && !isEstimating) {
                callbacks.setEstimateText(
                    estimateLabel(rough, sampled = false, exact = false)
                )
            }
        }
    }

    fun deleteEstimateTempVideo() {
        // 删大文件移 IO 线程（G40），引用先清防并发复用已删文件
        val file = estimateTempVideo
        estimateTempVideo = null
        estimateTempVideoUri = null
        if (file != null) {
            scope.launch(Dispatchers.IO) { file.delete() }
        }
    }

    /** 抽样入口：同键命中缓存不重跑；否则真转样本推算，可取消、60 秒超时 */
    fun start(inputs: Inputs?) {
        if (callbacks.isConverting()) {
            callbacks.showToast("正在转换中，请稍候...")
            return
        }
        if (inputs == null || inputs.segments.isEmpty()) {
            callbacks.showToast("请先选择视频")
            return
        }
        val key = inputs.cacheKey()
        estimateCache.get(key)?.let { cached ->
            logger.i(
                "MainActivity",
                "抽样预估命中缓存，预计 ${cached.first} bytes，不重跑样本"
            )
            callbacks.setEstimateText(
                estimateLabel(cached.first, sampled = true, exact = cached.second)
            )
            return
        }

        isEstimating = true
        callbacks.onEstimatingChanged()
        estimateGeneration++
        callbacks.setEstimatingUi(true)
        callbacks.setEstimateText("正在抽样预估…（真转约 2 秒样本）")

        var refreshAfter = false
        estimateJob = scope.launch {
            try {
                val result = runSampleEstimate(inputs)
                // 完成时重算键比对（G32）：期间参数/片段/选片若变，
                // 旧结果不入缓存不显示，刷新为当前口径
                if (result != null && callbacks.currentCacheKey() != key) {
                    logger.w("MainActivity", "抽样期间参数已变，旧预估结果作废")
                    refreshAfter = true
                } else if (result != null) {
                    putEstimateCache(key, result.first, result.second)
                    callbacks.setEstimateText(
                        estimateLabel(
                            result.first, sampled = true, exact = result.second
                        )
                    )
                } else {
                    val rough = withContext(Dispatchers.IO) {
                        estimateGifSizeBlocking(
                            appContext, logger, inputs.uri,
                            inputs.ffmpegConfig, inputs.gifskiConfig,
                            inputs.totalDurationMs
                        )
                    }
                    callbacks.setEstimateText(
                        "抽样预估失败，预计约 ${formatSize(rough)}" +
                            "（粗估，未计文字等影响）"
                    )
                    callbacks.showToast("抽样预估失败，已显示粗估")
                }
            } catch (e: CancellationException) {
                refreshAfter = true
                callbacks.showToast("已取消抽样预估")
                throw e
            } catch (e: Exception) {
                logger.e("MainActivity", "抽样预估异常，回退粗估", e)
                refreshAfter = true
            } finally {
                isEstimating = false
                callbacks.onEstimatingChanged()
                estimateJob = null
                callbacks.setEstimatingUi(false)
                if (refreshAfter) callbacks.refreshDisplay()
            }
        }
    }

    /**
     * 真转抽样窗口到临时文件（不存相册）并外推预计大小。参数与正式
     * 转换完全相同，只是片段换成抽样窗口、超时更短。失败/超时返回
     * null，取消抛 CancellationException；临时样本文件必清理。
     * @return 预计字节数 to 是否整片样本
     */
    private suspend fun runSampleEstimate(
        inputs: Inputs
    ): Pair<Long, Boolean>? {
        val segmentsSnapshot = inputs.segments
        val ffmpegConfig = inputs.ffmpegConfig
        val gifskiConfig = inputs.gifskiConfig
        val plan = SampleEstimator.planWindows(segmentsSnapshot)
        if (plan.windows.isEmpty()) return null
        val totalMs = segmentsSnapshot.sumOf { it.end - it.start }
        val sampleGif = File(
            appContext.cacheDir,
            "temp_gif_sample_${System.currentTimeMillis()}.gif"
        )
        try {
            val videoPath = withContext(Dispatchers.IO) {
                ensureEstimateTempVideo(inputs.uri)
            }
            val sourceFps = withContext(Dispatchers.IO) {
                videoConverter.readSourceFps(videoPath)
            }
            val effectiveFps = SampleEstimator.effectiveFps(
                ffmpegConfig, sourceFps
            )
            val totalFrames = SampleEstimator.frameCountForSegments(
                segmentsSnapshot, effectiveFps
            )
            val sampleFrames = SampleEstimator.frameCountForSegments(
                plan.windows, effectiveFps
            )
            logger.i(
                "MainActivity",
                "抽样预估开始: 窗口=${plan.windows} 整片样本=${plan.exact} " +
                    "总时长=${totalMs}ms 样本时长=${plan.sampleDurationMs}ms " +
                    "源帧率=${sourceFps ?: "未知"} 生效帧率=$effectiveFps " +
                    "总帧数=$totalFrames 样本帧数=$sampleFrames " +
                    "最大宽=${ffmpegConfig.resolution} " +
                    "原分辨率=${ffmpegConfig.useOriginalResolution} " +
                    "缩放=${ffmpegConfig.scaleAlgorithm} " +
                    "抖动=${ffmpegConfig.zscaleDither} " +
                    "quality=${gifskiConfig.quality} " +
                    "motion=${gifskiConfig.motionQuality} " +
                    "lossy=${gifskiConfig.lossyQuality} " +
                    "fast=${gifskiConfig.fastMode} speed=${gifskiConfig.speed}"
            )
            var errorMessage: String? = null
            var succeeded = false
            val completed = withTimeoutOrNull(SAMPLE_ESTIMATE_TIMEOUT_MS) {
                videoConverter.convert(
                    inputPath = videoPath,
                    outputPath = sampleGif.absolutePath,
                    startTimeMs = 0L,
                    durationMs = plan.sampleDurationMs.coerceAtLeast(1L),
                    ffmpegConfig = ffmpegConfig,
                    gifskiConfig = gifskiConfig,
                    segments = plan.windows,
                    textOverlay = inputs.textOverlay,
                    timeoutMs = SAMPLE_ESTIMATE_TIMEOUT_MS
                ).collect { result ->
                    when (result) {
                        is ConversionResult.Success -> succeeded = true
                        is ConversionResult.Error ->
                            errorMessage = result.message
                        is ConversionResult.Progress -> Unit
                    }
                }
                true
            }
            if (completed == null) {
                videoConverter.cancelConversion()
                logger.w(
                    "MainActivity",
                    "抽样预估超时（${SAMPLE_ESTIMATE_TIMEOUT_MS / 1000}秒），回退粗估"
                )
                return null
            }
            if (!succeeded || !sampleGif.isFile || sampleGif.length() <= 0L) {
                logger.w(
                    "MainActivity",
                    "抽样预估失败: ${errorMessage ?: "样本文件无效"}，回退粗估"
                )
                return null
            }
            val sampleBytes = sampleGif.length()
            val estimated = if (plan.exact) {
                sampleBytes
            } else {
                SampleEstimator.extrapolateBytes(
                    sampleBytes, sampleFrames, totalFrames
                )
            }
            val rough = withContext(Dispatchers.IO) {
                estimateGifSizeBlocking(
                    appContext, logger, inputs.uri, ffmpegConfig,
                    gifskiConfig, totalMs
                )
            }
            logger.i(
                "MainActivity",
                "抽样预估完成: 样本字节=$sampleBytes 样本帧数=$sampleFrames " +
                    "总帧数=$totalFrames 预计大小=$estimated bytes " +
                    "（${formatSize(estimated)}，整片样本=${plan.exact}），" +
                    "粗估对照=$rough bytes"
            )
            return estimated to plan.exact
        } finally {
            if (sampleGif.exists() && !sampleGif.delete()) {
                logger.w("MainActivity", "删除抽样临时文件失败: ${sampleGif.name}")
            }
        }
    }

    /** 抽样用源视频副本：同一选片复用，换片重拷；阻塞 IO，须在 IO 线程调用 */
    private suspend fun ensureEstimateTempVideo(uri: Uri): String {
        val existing = estimateTempVideo
        if (existing != null && existing.isFile && existing.length() > 0L &&
            estimateTempVideoUri == uri.toString()
        ) {
            return existing.absolutePath
        }
        // 本函数已在 IO 线程，旧副本同步删（异步删会与新副本登记竞态）
        estimateTempVideo?.delete()
        estimateTempVideo = null
        estimateTempVideoUri = null
        val tempFile = File(
            appContext.cacheDir,
            "temp_video_estimate_${System.currentTimeMillis()}.mp4"
        )
        try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    // 分块复制查取消（G33），取消删半截（下方 catch）
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw AppException.FileException("无法打开视频输入流")
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
        estimateTempVideo = tempFile
        estimateTempVideoUri = uri.toString()
        logger.d("MainActivity", "抽样源视频副本就绪: ${tempFile.name}")
        return tempFile.absolutePath
    }

    companion object {
        // 抽样预估总超时：样本约 2 秒，60 秒足够慢速设备；超时回退粗估
        private const val SAMPLE_ESTIMATE_TIMEOUT_MS = 60_000L
    }
}
