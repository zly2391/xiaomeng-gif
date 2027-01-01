package com.example.gifconverter.converter

import android.content.Context
import android.net.Uri
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.estimator.estimateGifSizeBlocking
import com.example.gifconverter.estimator.formatSize
import com.example.gifconverter.exception.AppException
import com.example.gifconverter.export.exportGifToDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

// 阶段6下半自 MainActivity 迁出（只搬不改语义）：application 作用域转换持有者。
/** 转换结局分类（纯判定，可单测） */
internal enum class ConversionOutcomeKind {
    SUCCESS,
    EXPORT_FAILED,
    ERROR,
    CANCELLED,
    EXCEPTION
}

/** 只有成功才清选片；失败/取消/导出失败保留选片可直接重试 */
internal fun shouldClearSelectionOnOutcome(kind: ConversionOutcomeKind): Boolean =
    kind == ConversionOutcomeKind.SUCCESS

internal fun conversionStageText(stage: ConversionStage): String = when (stage) {
    ConversionStage.VALIDATION -> "正在校验参数..."
    ConversionStage.PREPARATION -> "正在准备转换..."
    ConversionStage.FRAME_EXTRACTION -> "正在提取画面..."
    ConversionStage.GIF_GENERATION -> "正在生成 GIF..."
    ConversionStage.CLEANUP -> "正在清理..."
    ConversionStage.COMPLETED -> "转换完成"
}

/**
 * application 作用域的转换持有者：正式转换+导出在这里跑，
 * 不随 Activity 旋转/重建取消；Activity 通过 [state] 接回进度，
 * 结局用 [consumeFinished] 原子消费、只处理一次（成功弹窗/失败提示）。
 * 进程被杀时持有者随进程消失，选片靠 onSaveInstanceState 恢复后可重试。
 * 内部组件一律 applicationContext 构造，不持有 Activity。
 * 注意与抽样预估的 VideoConverter 是两个实例（取消互不影响），
 * 主页已用 isConverting/isEstimating 保证两者不同时跑。
 */
internal object ConversionHolder {

    sealed interface State {
        object Idle : State
        data class Running(
            val title: String,
            val detail: String,
            val percent: Int
        ) : State

        data class Finished(val id: Long, val outcome: Outcome) : State
    }

    sealed interface Outcome {
        val kind: ConversionOutcomeKind

        data class Success(
            val gifUri: Uri,
            val fileSize: Long,
            val locationLabel: String = "",
            // 转换提示（预算 WARN/zscale 回退），成功弹窗一并显示
            val notice: String = ""
        ) : Outcome {
            override val kind = ConversionOutcomeKind.SUCCESS
        }

        data class ExportFailed(val fileSize: Long) : Outcome {
            override val kind = ConversionOutcomeKind.EXPORT_FAILED
        }

        data class Error(val message: String) : Outcome {
            override val kind = ConversionOutcomeKind.ERROR
        }

        object Cancelled : Outcome {
            override val kind = ConversionOutcomeKind.CANCELLED
        }

        data class ExceptionFailure(val error: Throwable) : Outcome {
            override val kind = ConversionOutcomeKind.EXCEPTION
        }
    }

    data class Request(
        val sourceUri: Uri,
        val segmentStartMs: Long,
        val durationMs: Long,
        val segments: List<TimeRange>,
        val ffmpegConfig: AppConfig.FFmpegConfig,
        val gifskiConfig: AppConfig.GifskiConfig,
        val textOverlay: TextOverlayConfig,
        // 同键抽样缓存推算值；null 时持有者在 IO 线程算粗估
        val cachedEstimateBytes: Long?,
        val cachedEstimateExact: Boolean,
        val totalDurationMs: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var converter: VideoConverter? = null
    private var nextFinishedId = 0L

    val isRunning: Boolean get() = _state.value is State.Running

    /**
     * 已在转换中、或上一结局尚未被 Activity 消费时返回 false
     * （防新转换覆盖未弹窗/未提示的结局）；否则登记 Running 并启动。
     */
    @Synchronized
    fun start(context: Context, request: Request): Boolean {
        if (_state.value !is State.Idle) return false
        val appContext = context.applicationContext
        val logger = Logger.getInstance(appContext)
        val videoConverter = converter
            ?: VideoConverter(appContext).also { converter = it }
        val settingsManager = SettingsManager(appContext)
        _state.value = State.Running("正在准备...", "正在复制视频文件...", 0)
        job = scope.launch {
            runConversion(appContext, logger, settingsManager, videoConverter, request)
        }
        return true
    }

    /** 取消按钮入口：job cancel + 结束 FFmpeg/Gifski 子进程，两路都做 */
    @Synchronized
    fun cancel() {
        job?.cancel()
        converter?.cancelConversion()
    }

    /** 结局只消费一次：id 仍为当前 Finished 才置 Idle 并返回 true */
    @Synchronized
    fun consumeFinished(id: Long): Boolean {
        val current = _state.value
        if (current is State.Finished && current.id == id) {
            _state.value = State.Idle
            job = null
            return true
        }
        return false
    }

    @Synchronized
    private fun finish(outcome: Outcome) {
        _state.value = State.Finished(++nextFinishedId, outcome)
    }

    private fun updateRunning(
        title: String? = null,
        detail: String? = null,
        percent: Int? = null
    ) {
        _state.update { current ->
            if (current is State.Running) {
                current.copy(
                    title = title ?: current.title,
                    detail = detail ?: current.detail,
                    percent = percent ?: current.percent
                )
            } else {
                current
            }
        }
    }

    private suspend fun runConversion(
        appContext: Context,
        logger: Logger,
        settingsManager: SettingsManager,
        videoConverter: VideoConverter,
        request: Request
    ) {
        val outputName = "gif_${System.currentTimeMillis()}.gif"
        val tempGif = File(
            appContext.cacheDir, "temp_gif_${System.currentTimeMillis()}.gif"
        )
        var tempVideo: File? = null
        var outcomeDelivered = false
        fun finishOnce(outcome: Outcome) {
            if (!outcomeDelivered) {
                outcomeDelivered = true
                finish(outcome)
            }
        }
        try {
            // 转换开始前给出体积预估，避免用户对结果大小完全没预期
            val cachedBytes = request.cachedEstimateBytes
            val sizeEstimate = cachedBytes ?: withContext(Dispatchers.IO) {
                estimateGifSizeBlocking(
                    appContext, logger, request.sourceUri,
                    request.ffmpegConfig, request.gifskiConfig,
                    request.totalDurationMs
                )
            }
            val estimateKind = when {
                cachedBytes != null && request.cachedEstimateExact -> "整片样本"
                cachedBytes != null -> "抽样推算"
                else -> "粗估"
            }
            logger.i(
                "MainActivity",
                "转换前预计大小: $sizeEstimate bytes" +
                    "（${formatSize(sizeEstimate)}，$estimateKind）"
            )
            updateRunning(
                detail = "预计输出约 ${formatSize(sizeEstimate)}" +
                    "（$estimateKind），正在复制视频文件..."
            )
            val videoPath = withContext(Dispatchers.IO) {
                val tempFile = File(
                    appContext.cacheDir,
                    "temp_video_${System.currentTimeMillis()}.mp4"
                )
                tempVideo = tempFile
                try {
                    appContext.contentResolver.openInputStream(request.sourceUri)
                        ?.use { input ->
                            tempFile.outputStream().use { output ->
                                // 分块复制查取消（阶段6 G33）：大文件阻塞
                                // copyTo 期间取消不生效、半截文件留存
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                }
                            }
                        } ?: throw AppException.FileException("无法打开视频输入流")
                } catch (e: Exception) {
                    // 取消/失败删半截副本，不留残件
                    if (tempFile.exists()) tempFile.delete()
                    throw e
                }
                logger.d("MainActivity", "文件复制完成: ${tempFile.name}")
                tempFile.absolutePath
            }
            var conversionNotice = ""
            videoConverter.convert(
                inputPath = videoPath,
                outputPath = tempGif.absolutePath,
                startTimeMs = request.segmentStartMs,
                durationMs = request.durationMs,
                ffmpegConfig = request.ffmpegConfig,
                gifskiConfig = request.gifskiConfig,
                segments = request.segments,
                textOverlay = request.textOverlay,
                onProgress = { progress ->
                    val percent = (progress * 100).toInt().coerceIn(0, 100)
                    updateRunning(
                        detail = if (conversionNotice.isEmpty()) {
                            "正在生成 GIF... $percent%"
                        } else {
                            "$conversionNotice（$percent%）"
                        },
                        percent = percent
                    )
                },
                onNotice = { message ->
                    // WARN/回退提示进进度区，不只记日志、不阻断
                    conversionNotice = message
                    updateRunning(title = "提示", detail = message)
                }
            ).collect { result ->
                when (result) {
                    is ConversionResult.Progress -> updateRunning(
                        title = conversionStageText(result.stage),
                        detail = result.detail
                    )
                    is ConversionResult.Success -> {
                        // 预估 vs 实际对照日志，便于真机核对抽样/粗估误差
                        val errorPercent = if (sizeEstimate > 0) {
                            (result.fileSize - sizeEstimate) * 100.0 / sizeEstimate
                        } else {
                            0.0
                        }
                        logger.i(
                            "MainActivity",
                            "预计大小对照: 预计=$sizeEstimate bytes（$estimateKind），" +
                                "实际=${result.fileSize} bytes，" +
                                "误差=${String.format(Locale.US, "%+.1f%%", errorPercent)}"
                        )
                        // 导出复制在 IO 线程，不阻塞主线程；文案明确正在保存
                        updateRunning(
                            title = "正在保存…",
                            detail = "正在保存…",
                            percent = 100
                        )
                        val exported = withContext(Dispatchers.IO) {
                            exportGifToDestination(
                                appContext, settingsManager, logger,
                                tempGif, outputName
                            )
                        }
                        if (exported != null) {
                            finishOnce(
                                Outcome.Success(
                                    exported.uri, result.fileSize,
                                    exported.locationLabel,
                                    result.notices.joinToString("\n")
                                )
                            )
                        } else {
                            finishOnce(Outcome.ExportFailed(result.fileSize))
                        }
                    }
                    is ConversionResult.Error ->
                        finishOnce(Outcome.Error(result.message))
                }
            }
            if (!outcomeDelivered) {
                // Flow 正常结束却没给 Success/Error：按失败处理，保留选片重试
                finishOnce(Outcome.Error("转换未完成"))
            }
        } catch (e: CancellationException) {
            // 导出已成功交付后再被取消（如保存中点取消但文件已落盘）不覆盖结局
            finishOnce(Outcome.Cancelled)
        } catch (e: AppException) {
            finishOnce(Outcome.ExceptionFailure(e))
        } catch (e: Exception) {
            // 用户主动取消时子进程被结束，这里把异常还原为取消语义
            if (!currentCoroutineContext().isActive) {
                finishOnce(Outcome.Cancelled)
            } else {
                finishOnce(Outcome.ExceptionFailure(e))
            }
        } finally {
            // 临时文件两路结局都清；选片清/留由 Activity 按结局决定
            tempGif.delete()
            tempVideo?.delete()
        }
    }
}
