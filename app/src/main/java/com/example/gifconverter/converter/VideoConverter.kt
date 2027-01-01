package com.example.gifconverter.converter

import android.content.Context
import com.example.gifconverter.BinaryManager
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.exception.AppException
import com.example.gifconverter.processor.MediaProcessor
import com.example.gifconverter.processor.SourceProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.File

class VideoConverter(appContext: Context) {

    // 只持有 applicationContext，避免长生命周期持有 Activity 造成泄漏
    private val context: Context = appContext.applicationContext
    private val logger = Logger.getInstance(this.context)
    private val binaryManager = BinaryManager(this.context)
    private val mediaProcessor = MediaProcessor(this.context, binaryManager, logger)

    init {
        cleanupOldTempDirs()
    }

    /**
     * 取消当前正在执行的转换
     */
    fun cancelConversion() {
        mediaProcessor.cancelConversion()
    }

    /** 读取源帧率（抽样预估算生效帧率/总帧数用，口径与转换入口一致） */
    fun readSourceFps(inputPath: String): Float? = mediaProcessor.readSourceFps(inputPath)

    fun convert(
        inputPath: String,
        outputPath: String,
        startTimeMs: Long,
        durationMs: Long,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        segments: List<TimeRange> = emptyList(),
        textOverlay: TextOverlayConfig? = null,
        onProgress: ((Float) -> Unit)? = null,
        onNotice: ((String) -> Unit)? = null,
        // 总超时透传 MediaProcessor：正式转换默认 5 分钟，抽样预估传更短
        timeoutMs: Long = 5 * 60 * 1000L
    ): Flow<ConversionResult> = flow {
        // 阶段6：旧版在此建 conversion_* 临时目录但从不使用（管道直转），已删；
        // 旧版本遗留目录仍由 init 的 cleanupOldTempDirs 按 24h 清理。
        try {
            emit(ConversionResult.Progress(ConversionStage.VALIDATION, 0f, "验证输入参数"))

            // C-I7：转换入口真正执行配置校验（含 NaN/Infinity、deband、crop）；
            // 帧率×速度按生效帧率在 MediaProcessor 解析后复检，此处不误杀
            val configErrors = AppConfig(ffmpegConfig, gifskiConfig).validate()
            if (configErrors.isNotEmpty()) {
                throw ConversionException(
                    "转换参数无效: ${configErrors.joinToString("；")}",
                    ConversionStage.VALIDATION
                )
            }

            // C-I8：输入可读/大小/时长校验，片段钳制合并，输入=输出拦截
            // 一次探测供校验时长与管线帧率/尺寸共用（阶段6 S5，
            // 旧版校验、帧率、尺寸各开一次 retriever/extractor）
            val probe = SourceProbe.probeFile(inputPath, logger)
            val normalizedSegments = validateInput(
                inputPath, outputPath, startTimeMs, durationMs, segments,
                probe.durationMs
            )

            emit(ConversionResult.Progress(ConversionStage.PREPARATION, 0.1f, "准备转换环境"))
            ensureOutputDirectory(outputPath)

            logConversionInfo(startTimeMs, durationMs, normalizedSegments.size, ffmpegConfig)

            // 使用管道化 FFmpeg + Gifski 转换
            emit(ConversionResult.Progress(ConversionStage.GIF_GENERATION, 0.2f, "正在使用管道化 FFmpeg + Gifski 转换"))
            logger.i("VideoConverter", "开始管道化转换")
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("转换已取消")
            }
            val pipeResult = try {
                val result = mediaProcessor.convertWithPipe(
                    inputPath = inputPath,
                    outputPath = outputPath,
                    startTimeMs = startTimeMs,
                    durationMs = durationMs,
                    sourceProbe = probe,
                    ffmpegConfig = ffmpegConfig,
                    gifskiConfig = gifskiConfig,
                    segments = normalizedSegments,
                    textOverlay = textOverlay,
                    onProgress = onProgress,
                    onNotice = onNotice,
                    timeoutMs = timeoutMs
                )
                logger.i("VideoConverter", "管道化转换成功")
                result
            } catch (e: CancellationException) {
                // 取消不报成转换失败
                throw e
            } catch (e: Exception) {
                logger.e("VideoConverter", "管道化转换失败: ${e.message}", e)
                throw e
            }

            emit(ConversionResult.Progress(ConversionStage.GIF_GENERATION, 0.95f, "GIF生成完成"))
            emit(ConversionResult.Progress(ConversionStage.CLEANUP, 0.98f, "清理临时文件"))

            val outputFile = File(outputPath)
            emit(ConversionResult.Success(
                outputPath = outputPath,
                fileSize = outputFile.length(),
                // 实际帧数（ffmpeg progress frame=，读不到为逐片段预计值）
                frameCount = pipeResult.frameCount
                    .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                durationMs = durationMs,
                notices = pipeResult.notices
            ))

        } catch (e: CancellationException) {
            // 用户取消：向上抛出，不要当作普通错误处理
            throw e
        } catch (e: ConversionException) {
            logger.e("VideoConverter", "转换失败: ${e.stage}", e)
            emit(ConversionResult.Error(e.message ?: "转换失败", e.stage, e))
        } catch (e: Exception) {
            logger.e("VideoConverter", "转换失败", e)
            emit(ConversionResult.Error(e.message ?: "未知错误", ConversionStage.VALIDATION, e))
        }
    }.flowOn(Dispatchers.IO)

    private fun cleanupOldTempDirs() {
        val cacheDir = context.cacheDir
        val thresholdTime = System.currentTimeMillis() - 24 * 60 * 60 * 1000

        cacheDir.listFiles { file ->
            file.isDirectory && file.name.startsWith("conversion_")
        }?.forEach { dir ->
            if (dir.lastModified() < thresholdTime) {
                try {
                    dir.deleteRecursively()
                    logger.i("VideoConverter", "清理过期临时目录: ${dir.name}")
                } catch (e: Exception) {
                    logger.w("VideoConverter", "清理临时目录失败: ${dir.name}", e)
                }
            }
        }
    }

    /**
     * 输入校验并返回归一化片段：
     * - 输入文件须存在、可读、非空，且能读出视频时长；
     * - 输入与输出规范化后相同则拦截，防止毁掉源文件；
     * - 片段负值钳到 0、超长钳到视频时长、排序并合并重叠/相邻；
     * - 未提供片段时按 startTimeMs/durationMs 生成并同样钳制。
     */
    private fun validateInput(
        inputPath: String,
        outputPath: String,
        startTimeMs: Long,
        durationMs: Long,
        segments: List<TimeRange>,
        probedDurationMs: Long
    ): List<TimeRange> {
        if (inputPath.isBlank() || outputPath.isBlank()) {
            throw ConversionException("输入/输出路径不能为空", ConversionStage.VALIDATION)
        }
        val videoFile = File(inputPath)
        if (!videoFile.isFile || !videoFile.canRead()) {
            throw ConversionException("视频文件不存在或不可读", ConversionStage.VALIDATION)
        }
        if (videoFile.length() <= 0L) {
            throw ConversionException("视频文件为空", ConversionStage.VALIDATION)
        }
        if (startTimeMs < 0) {
            throw ConversionException("开始时间不能为负数", ConversionStage.VALIDATION)
        }
        if (durationMs <= 0) {
            throw ConversionException("持续时间必须大于0", ConversionStage.VALIDATION)
        }

        val inputCanonical = runCatching { videoFile.canonicalPath }.getOrNull()
        val outputCanonical = runCatching { File(outputPath).canonicalPath }.getOrNull()
        if (inputCanonical != null && inputCanonical == outputCanonical) {
            throw ConversionException("输出文件不能与输入文件相同", ConversionStage.VALIDATION)
        }

        var durationMs = probedDurationMs
        if (durationMs <= 0L) {
            // 时长探测假阴性兜底（阶段2）：已选片段时以最晚片段终点
            // 作为估算时长继续转换并明确记日志，不再硬失败；
            // 无片段时无从估算，仍报错。
            val segmentEnd = segments.maxOfOrNull { it.end } ?: 0L
            if (segmentEnd > 0L) {
                durationMs = segmentEnd
                logger.w(
                    "VideoConverter",
                    "无法读取视频时长，按最晚片段终点估算 ${durationMs}ms 继续转换"
                )
            } else {
                throw ConversionException(
                    "无法读取视频时长，文件可能已损坏或格式不受支持",
                    ConversionStage.VALIDATION
                )
            }
        }

        val rawSegments = if (segments.isNotEmpty()) {
            segments
        } else {
            if (startTimeMs >= durationMs) {
                throw ConversionException("开始时间超出视频时长", ConversionStage.VALIDATION)
            }
            listOf(TimeRange(startTimeMs, startTimeMs + durationMs))
        }

        val cleaned = rawSegments.mapNotNull { segment ->
            val start = segment.start.coerceIn(0L, durationMs)
            val end = segment.end.coerceIn(0L, durationMs)
            if (end > start) TimeRange(start, end) else null
        }.sortedBy { it.start }

        val merged = mutableListOf<TimeRange>()
        for (segment in cleaned) {
            val last = merged.lastOrNull()
            if (last != null && segment.start <= last.end) {
                if (segment.end > last.end) {
                    last.end = segment.end
                }
            } else {
                merged.add(TimeRange(segment.start, segment.end))
            }
        }
        if (merged.isEmpty()) {
            throw ConversionException("没有可转换的片段", ConversionStage.VALIDATION)
        }
        return merged
    }

    private fun ensureOutputDirectory(outputPath: String) {
        File(outputPath).parentFile?.let { dir ->
            if (!dir.exists() && !dir.mkdirs()) {
                throw ConversionException("无法创建输出目录", ConversionStage.PREPARATION)
            }
            if (!dir.isDirectory || !dir.canWrite()) {
                throw ConversionException("输出目录不可写", ConversionStage.PREPARATION)
            }
        }
    }

    private fun logConversionInfo(
        startTimeMs: Long,
        durationMs: Long,
        segmentCount: Int,
        config: AppConfig.FFmpegConfig
    ) {
        // 不记录输入/输出全路径（隐私），只记转换参数；DEBUG 级别 release 不落盘
        logger.d("VideoConverter", "开始生成 GIF:")
        logger.d("VideoConverter", "  开始时间: ${startTimeMs}ms")
        logger.d("VideoConverter", "  持续时间: ${durationMs}ms")
        logger.d("VideoConverter", "  片段数: $segmentCount")
        logger.d("VideoConverter", "  FPS: ${config.fps}")
        logger.d("VideoConverter", "  分辨率: ${config.resolution}")
        logger.d("VideoConverter", "  宽高比: ${config.aspectRatio.description}")
    }


    /**
     * 转换异常（阶段6 G12 错误模型收敛）：并入 [AppException] 单一
     * 异常层级（继承其 ConversionException 并携带阶段），对外结果
     * 仍统一走 [ConversionResult]；不再三套并存各抛各的。
     */
    class ConversionException(
        message: String,
        val stage: ConversionStage
    ) : AppException.ConversionException(message)
}
