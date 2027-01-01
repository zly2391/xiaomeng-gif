package com.example.gifconverter.processor

import android.content.Context
import com.example.gifconverter.BinaryManager
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.VideoConverter
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TextOverlayRenderer
import com.example.gifconverter.editor.TimeRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * 转换编排层（重构阶段2 拆层后）：校验→探测→构造命令→跑进程→落盘。
 * 命令构造在 [FfmpegCommandBuilder]、进程运行在 [ProcessRunner]、
 * 落盘校验在 [GifOutputCommitter]、源探测在 [SourceProbe]；
 * 本类只保留单飞/取消全局状态与串联逻辑。
 */
class MediaProcessor(
    appContext: Context,
    private val binaryManager: BinaryManager,
    private val logger: Logger
) {

    // 只持有 applicationContext，避免长生命周期持有 Activity 造成泄漏
    private val context: Context = appContext.applicationContext

    // 进程运行层：取消状态以 lambda 注入，单飞/取消全局状态仍在本类 companion
    private val runner = ProcessRunner(logger) { cancelled }

    /** 读取源帧率（抽样预估算总帧数用，与转换入口 autoFps 解析同一口径） */
    fun readSourceFps(inputPath: String): Float? =
        SourceProbe.readSourceFps(inputPath, logger)

    /** 转换结果：实际帧数 + 用户可见提示（WARN 预算/zscale 回退）。 */
    data class PipeResult(
        val frameCount: Long,
        val notices: List<String> = emptyList()
    )

    companion object {
        // 双进程统一总超时（不再管道/ffmpeg/gifski 各等 5 分钟叠加到约 15 分钟）
        private const val TOTAL_TIMEOUT_MS = 5 * 60 * 1000L

        // C-I3：转换状态进程级共享单飞。多个 MediaProcessor/VideoConverter
        // 实例并发转换时互相覆盖登记、误清对方进程、截断同一输出，
        // 故互斥锁与取消状态都放在 companion 中全局唯一。
        private val conversionMutex = Mutex()

        @Volatile
        private var conversionRunning = false

        @Volatile
        private var cancelled = false

        // 当前正在运行的子进程，供取消操作主动结束；只由运行中的转换登记/清理
        @Volatile
        private var activeProcesses: List<Process> = emptyList()

    }

    /**
     * 取消当前正在执行的转换：置取消标志并结束所有已登记子进程；
     * 宽限期后仍未退出的进程在后台线程强杀，避免阻塞调用方（可能是主线程）。
     * 无转换运行时不置标志，避免误杀下一次转换；
     * 转换启动前的取消由协程 Job 取消覆盖（convertWithPipe 入口检查）。
     */
    fun cancelConversion() {
        if (!conversionRunning) {
            logger.d("MediaProcessor", "当前无转换运行，忽略取消请求")
            return
        }
        cancelled = true
        val processes = activeProcesses
        processes.forEach { process -> runCatching { process.destroy() } }
        if (processes.isNotEmpty()) {
            Thread {
                if (!runner.awaitAllExitQuietly(processes, ProcessRunner.DESTROY_GRACE_MS)) {
                    processes.forEach { process -> runner.forceDestroy(process) }
                    runner.awaitAllExitQuietly(processes, ProcessRunner.FORCE_KILL_GRACE_MS)
                }
            }.apply {
                isDaemon = true
                name = "conversion-cancel"
            }.start()
        }
        logger.i("MediaProcessor", "已请求取消转换")
    }

    /**
     * 管道化转换（阻塞式，须在 IO 线程调用）。
     * 取消语义：cancelConversion() 或调用方协程取消都会打断等待，
     * 并抛 CancellationException（不报成转换失败）。
     */
    suspend fun convertWithPipe(
        inputPath: String,
        outputPath: String,
        startTimeMs: Long,
        durationMs: Long,
        // 调用方已探测时透传，避免重复探测（S5）；null 时本层自探
        sourceProbe: SourceProbe.FileProbe? = null,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        segments: List<TimeRange> = emptyList(),
        textOverlay: TextOverlayConfig? = null,
        onProgress: ((Float) -> Unit)? = null,
        // 用户可见提示（预算 WARN/zscale 回退），发生时即回调、
        // 成功结果里也带回，不只记日志
        onNotice: ((String) -> Unit)? = null,
        // 总超时：正式转换默认 5 分钟；抽样预估传更短上限，超时即放弃回退粗估
        timeoutMs: Long = TOTAL_TIMEOUT_MS
    ): PipeResult {
        val callerJob = currentCoroutineContext()[Job]
        // C-I3：单飞，第二个转换直接报错而不是与第一个互相干扰
        if (!conversionMutex.tryLock()) {
            throw VideoConverter.ConversionException(
                "已有转换正在进行，请等待其完成或先取消",
                ConversionStage.PREPARATION
            )
        }
        conversionRunning = true
        cancelled = false
        var tempOutputFile: File? = null
        // 文字叠加临时 PNG（用完清理，失败/取消同样清理）
        var textPngFile: File? = null
        // 临时文件是否已校验并落盘到最终位置；未落盘时 finally 负责删除临时文件
        var tempCommitted = false
        var ffmpegProcess: Process? = null
        var gifskiProcess: Process? = null
        var myProcesses: List<Process> = emptyList()
        val readerThreads = mutableListOf<Thread>()
        val notices = mutableListOf<String>()
        fun notifyUser(message: String) {
            if (message !in notices) notices.add(message)
            onNotice?.invoke(message)
        }

        try {
            throwIfCancelled(callerJob)
            logger.i("MediaProcessor", "使用管道化 FFmpeg + Gifski 转换")

            // C-I7：转换入口真正执行配置校验（含 NaN/Infinity、deband、crop）；
            // 此处源帧率未探测，帧率×速度组合校验延到解析出生效帧率后复检
            val configErrors = AppConfig(ffmpegConfig, gifskiConfig).validate()
            if (configErrors.isNotEmpty()) {
                throw VideoConverter.ConversionException(
                    "转换参数无效: ${configErrors.joinToString("；")}",
                    ConversionStage.VALIDATION
                )
            }

            validateInputFile(inputPath)

            // 生效帧率统一解析：极致画质按源帧率整除选取；手动帧率
            // 高于源帧率封顶（复制帧只涨体积，阶段2）。ffmpeg 抽帧与
            // gifski 时间轴必须用同一个生效值，故在此替换配置。
            val probe = sourceProbe ?: SourceProbe.probeFile(inputPath, logger)
            val sourceFps = probe.sourceFps
            // 生效帧率单源口径：autoFps 整除、手动封顶源帧率
            val resolvedFps = AppConfig.effectiveFps(ffmpegConfig, sourceFps)
            if (ffmpegConfig.autoFpsFromSource) {
                logger.i(
                    "MediaProcessor",
                    "自动帧率: 源帧率=${sourceFps ?: "未知"}, 输出帧率=$resolvedFps"
                )
            } else if (resolvedFps != ffmpegConfig.fps) {
                logger.w(
                    "MediaProcessor",
                    "手动帧率 ${ffmpegConfig.fps} 高于源帧率 ${sourceFps}，" +
                        "封顶为 $resolvedFps（避免复制帧）"
                )
            }
            // 线程总预算：滤镜线程不超过核数-1，给 Gifski 留核
            val cores = Runtime.getRuntime().availableProcessors()
            val effectiveThreads = ConversionBudget.effectiveThreads(
                ffmpegConfig.threads, cores
            )
            if (effectiveThreads != ffmpegConfig.threads) {
                logger.i(
                    "MediaProcessor",
                    "线程预算: 设置=${ffmpegConfig.threads}, 核数=$cores, 生效=$effectiveThreads"
                )
            }
            var effectiveFfmpegConfig = ffmpegConfig.copy(
                fps = resolvedFps, threads = effectiveThreads
            )
            // 生效帧率已解析（封顶/整除/未知源回退）：按生效值复检
            // 帧率×速度，超限明确报错，不再在 gifski 命令里静默钳速；
            // 源 15fps 设 30×2 生效 30 合法，真超限才拒
            AppConfig.speedValidationError(
                effectiveFfmpegConfig.fps, gifskiConfig.speed
            )?.let { error ->
                logger.w("MediaProcessor", "帧率×速度超限: $error")
                throw VideoConverter.ConversionException(
                    error, ConversionStage.VALIDATION
                )
            }
            // 输出宽度只解析一次：设置宽度为最大输出宽度，不超过裁剪后源可见
            // 宽度（小源不放大）；FFmpeg 缩放与 Gifski --width 共用同一生效值。
            // 多片段来自同一输入文件，尺寸一致，无需逐片段取保守值。
            val sourceSize = if (probe.displayWidth != null &&
                probe.displayHeight != null
            ) {
                probe.displayWidth to probe.displayHeight
            } else {
                null
            }
            val widthResolution = AppConfig.resolveOutputWidth(
                effectiveFfmpegConfig, sourceSize?.first, sourceSize?.second
            )
            val widthReason = when {
                effectiveFfmpegConfig.useOriginalResolution && sourceSize != null ->
                    "原视频分辨率"
                widthResolution.cappedBySource ->
                    "设置宽度超过裁剪后源宽，按源宽上限截断（不放大）"
                sourceSize == null -> "源尺寸未知，回退设置宽度"
                else -> "按设置宽度缩小"
            }
            logger.i(
                "MediaProcessor",
                "输出宽度: 设置=${effectiveFfmpegConfig.resolution}, " +
                    "源尺寸=${sourceSize?.let { "${it.first}x${it.second}" } ?: "未知"}, " +
                    "裁剪后可见宽=${widthResolution.visibleSourceWidth ?: "未知"}, " +
                    "生效=${widthResolution.effectiveWidth}（$widthReason）"
            )
            val outputFile = validateOutputFile(inputPath, outputPath)
            val outputDir = outputFile.parentFile

            // C-I12：转换前预检二进制，失败给出明确原因而不是笼统的管道错误
            binaryManager.checkBinaries()?.let { error ->
                throw VideoConverter.ConversionException(error, ConversionStage.PREPARATION)
            }

            // C-S2：gifski 先写同目录唯一临时文件，校验通过后才落盘到最终位置，
            // 失败/取消时只删临时文件，不截断或覆盖已有的好文件。
            // 临时文件与最终文件同目录，保证 rename 在同一文件系统内完成。
            var tempFile: File
            do {
                val tempName = "${outputFile.name}.${UUID.randomUUID()}.tmp"
                tempFile = if (outputDir != null) File(outputDir, tempName) else File(tempName)
            } while (tempFile.exists())
            tempOutputFile = tempFile

            val ffmpegPath = binaryManager.getFfmpegPath()
            val gifskiPath = binaryManager.getGifskiPath()

            // 归一化片段：未提供片段时按 startTimeMs/durationMs 生成单片段；
            // 负值钳到 0、排序并合并重叠，避免 trim 区间非法或重复编码
            val normalizedSegments = if (segments.isNotEmpty()) {
                normalizeSegments(segments)
            } else {
                if (startTimeMs < 0 || durationMs <= 0) {
                    throw VideoConverter.ConversionException(
                        "片段时间无效",
                        ConversionStage.VALIDATION
                    )
                }
                normalizeSegments(
                    listOf(
                        TimeRange(
                            startTimeMs,
                            startTimeMs + durationMs
                        )
                    )
                )
            }
            if (normalizedSegments.isEmpty()) {
                throw VideoConverter.ConversionException(
                    "没有可转换的片段",
                    ConversionStage.VALIDATION
                )
            }
            val totalDurationMs = normalizedSegments.sumOf { it.end - it.start }

            // 转换预算（重要①）：像素×帧数估算，超硬预算转换前拦截
            // 并给降档建议；总超时按预算推导，另加停滞检测（见管线等待）。
            // 抽样预估窗口小不会触发拦截，其短超时不被放宽。
            val formalConversion = timeoutMs >= TOTAL_TIMEOUT_MS
            val expectedFrames = FfmpegCommandBuilder.expectedFrameCount(
                normalizedSegments, effectiveFfmpegConfig.fps
            )
            val outputHeight = ConversionBudget.estimatedOutputHeight(
                widthResolution.effectiveWidth,
                widthResolution.visibleSourceWidth,
                widthResolution.visibleSourceHeight,
                effectiveFfmpegConfig.aspectRatio
            )
            val budget = ConversionBudget.assess(
                widthResolution.effectiveWidth, outputHeight, expectedFrames
            )
            logger.i(
                "MediaProcessor",
                "转换预算: 输出=${widthResolution.effectiveWidth}x$outputHeight, " +
                    "预计帧数=$expectedFrames, 像素帧=${budget.pixelFrames}, " +
                    "预计约 ${budget.estimatedSeconds} 秒, 判定=${budget.verdict}"
            )
            if (formalConversion &&
                budget.verdict == ConversionBudget.Verdict.WARN
            ) {
                // WARN 不阻断：转换前提示用户可能较慢（进度区+结果）
                notifyUser(
                    ConversionBudget.warnMessage(
                        widthResolution.effectiveWidth, outputHeight,
                        expectedFrames, budget
                    )
                )
            }
            if (formalConversion &&
                budget.verdict == ConversionBudget.Verdict.OVER
            ) {
                throw VideoConverter.ConversionException(
                    ConversionBudget.overBudgetMessage(
                        widthResolution.effectiveWidth, outputHeight,
                        expectedFrames, budget
                    ),
                    ConversionStage.VALIDATION
                )
            }
            val effectiveTimeoutMs = ConversionBudget.totalTimeoutMs(
                timeoutMs, formalConversion, budget
            )
            val stallTimeoutMs = ConversionBudget.stallTimeoutMs(
                formalConversion, effectiveTimeoutMs
            )

            // 剪辑文字：按生效输出宽渲染透明 PNG 作第二输入 overlay 叠加；
            // 无文字时不渲染、不加输入，管线与旧版完全一致（零回归）。
            // 抽样预估走同一入口，文字自动计入样本。
            val activeText = textOverlay?.sanitized()?.takeIf { it.isActive }
            var textOverlayUpscale = 1f
            if (activeText != null) {
                val png = File(
                    context.cacheDir,
                    "temp_text_overlay_${UUID.randomUUID()}.png"
                )
                // 极端大字长文时渲染侧按像素预算降采样，返回放大倍率，
                // FFmpeg scale 放大回原尺寸，overlay 定位比例不变
                val upscale = TextOverlayRenderer.renderPng(
                    activeText, widthResolution.effectiveWidth, png,
                    frameHeight = outputHeight
                ) ?: throw VideoConverter.ConversionException(
                    "文字渲染失败",
                    ConversionStage.PREPARATION
                )
                textOverlayUpscale = upscale
                textPngFile = png
                logger.i(
                    "MediaProcessor",
                    "文字叠加: 颜色=${TextOverlayConfig.hexOf(activeText.colorArgb)} " +
                        "描边=${activeText.strokeEnabled} 字号=${activeText.sizePercent}% " +
                        "位置=${activeText.posX},${activeText.posY} " +
                        "不透明度=${activeText.opacity} PNG=${png.length()} bytes" +
                        if (textOverlayUpscale > 1f) {
                            "（降采样渲染，导出放大 ${textOverlayUpscale}x）"
                        } else {
                            ""
                        }
                )
            }

            // 使用数组构建命令，避免字符串转义问题
            var ffmpegCommandList = FfmpegCommandBuilder.buildFrameExtractCommandArray(
                ffmpegPath, inputPath, normalizedSegments,
                effectiveFfmpegConfig, widthResolution.effectiveWidth,
                activeText, textPngFile?.absolutePath, textOverlayUpscale
            )
            val gifskiCommandList = FfmpegCommandBuilder.buildGifskiCommandArray(
                gifskiPath, tempFile.absolutePath, gifskiConfig,
                effectiveFfmpegConfig, widthResolution.effectiveWidth
            )
            // 命令构造已提为纯函数（无 Logger 依赖），原构造内日志改在调用点记，内容不变
            logger.i(
                "MediaProcessor",
                "构建缩放滤镜: ${AppConfig.buildScaleFilterString(
                    effectiveFfmpegConfig.scaleAlgorithm,
                    effectiveFfmpegConfig.zscaleDither,
                    widthResolution.effectiveWidth
                )}, 生效输出宽度: ${widthResolution.effectiveWidth}"
            )
            logger.i(
                "MediaProcessor",
                "Gifski 输出宽度: ${widthResolution.effectiveWidth}, " +
                    "帧率: ${gifskiCommandList[gifskiCommandList.indexOf("--fps") + 1]}"
            )

            // 完整命令含文件路径，只记 DEBUG（release 日志不落盘）
            logger.d("MediaProcessor", "FFmpeg 命令: ${ffmpegCommandList.joinToString(" ")}")
            logger.d("MediaProcessor", "Gifski 命令: ${gifskiCommandList.joinToString(" ")}")

            val nativeLibPath = context.applicationInfo.nativeLibraryDir

            // 管线执行 + zscale 回退（重要②）：ffmpeg 非零退出且本轮
            // 用了 zscale 时，自动以对应 swscale 档重试一次并注明；
            // HDR/10-bit/无色彩标记源的 zscale 失败由此可恢复，
            // 不承诺画质与 zscale 一致。取消/超时不重试。
            var pipelineResult: PipelineResult
            var attempt = 0
            // 重试共享同一总 deadline，不重置超时（复核修复）
            val pipelineDeadlineNanos = System.nanoTime() +
                effectiveTimeoutMs * 1_000_000L
            while (true) {
                attempt++
                val remainingMs = ((pipelineDeadlineNanos - System.nanoTime())
                    / 1_000_000L).coerceAtLeast(1_000L)
                pipelineResult = runPipeline(
                    ffmpegCommandList, gifskiCommandList, nativeLibPath,
                    totalDurationMs, remainingMs, stallTimeoutMs,
                    callerJob, onProgress
                ) { processes ->
                    // 登记累积不覆盖：上一轮强杀未退的进程仍可被取消清理
                    myProcesses = (myProcesses + processes).distinct()
                    activeProcesses = myProcesses
                    ffmpegProcess = processes.getOrNull(0)
                    gifskiProcess = processes.getOrNull(1)
                }
                readerThreads.addAll(pipelineResult.readerThreads)
                val fallback = if (pipelineResult.ffmpegExitCode != 0 && attempt == 1) {
                    FfmpegCommandBuilder.fallbackScaleAlgorithm(
                        effectiveFfmpegConfig.scaleAlgorithm
                    )
                } else {
                    null
                }
                if (fallback == null) break
                throwIfCancelled(callerJob)
                logger.w(
                    "MediaProcessor",
                    "FFmpeg 退出码 ${pipelineResult.ffmpegExitCode}（zscale 档 " +
                        "${effectiveFfmpegConfig.scaleAlgorithm}），自动回退 " +
                        "swscale 档 $fallback 重试一次"
                )
                // 回退提示用户：抖动随 zscale 一并丢失不静默
                notifyUser(
                    if (effectiveFfmpegConfig.zscaleDither !=
                        AppConfig.FFmpegConfig.ZscaleDither.NONE
                    ) {
                        "zscale 缩放失败，已自动回退 swscale 重试" +
                            "（zscale 抖动不生效）"
                    } else {
                        "zscale 缩放失败，已自动回退 swscale 重试"
                    }
                )
                effectiveFfmpegConfig =
                    effectiveFfmpegConfig.copy(scaleAlgorithm = fallback)
                ffmpegCommandList = FfmpegCommandBuilder.buildFrameExtractCommandArray(
                    ffmpegPath, inputPath, normalizedSegments,
                    effectiveFfmpegConfig, widthResolution.effectiveWidth,
                    activeText, textPngFile?.absolutePath, textOverlayUpscale
                )
                logger.d(
                    "MediaProcessor",
                    "回退 FFmpeg 命令: ${ffmpegCommandList.joinToString(" ")}"
                )
                if (tempFile.exists()) tempFile.delete()
            }
            val ffmpegFrameCount = pipelineResult.frameCount
            if (pipelineResult.ffmpegExitCode != 0) {
                throw VideoConverter.ConversionException(
                    "FFmpeg 执行失败，退出码: ${pipelineResult.ffmpegExitCode}",
                    ConversionStage.FRAME_EXTRACTION
                )
            }
            if (pipelineResult.gifskiExitCode != 0) {
                throw VideoConverter.ConversionException(
                    "Gifski 执行失败，退出码: ${pipelineResult.gifskiExitCode}",
                    ConversionStage.GIF_GENERATION
                )
            }

            // 落盘前最后确认未被取消，取消则不覆盖已有最终文件
            throwIfCancelled(callerJob)

            // C-S2：退出码为 0 还不够，临时文件须非空且带合法 GIF 文件头才落盘；
            // 空文件/截断文件在此报错，不会报成功，也不会覆盖已有最终文件。
            if (!GifOutputCommitter.isValidGifFile(tempFile, logger)) {
                throw VideoConverter.ConversionException(
                    "GIF生成失败，输出文件无效（不存在、为空或文件头不正确）",
                    ConversionStage.GIF_GENERATION
                )
            }
            GifOutputCommitter.commitTempOutput(tempFile, outputFile, logger)
            tempCommitted = true

            // 落盘前已校验临时文件（非空 + GIF 文件头），此处再确认最终文件非空
            if (!outputFile.exists() || outputFile.length() <= 0L) {
                throw VideoConverter.ConversionException(
                    "GIF生成失败，输出文件不存在或为空",
                    ConversionStage.GIF_GENERATION
                )
            }

            // 实际帧数以 ffmpeg progress 的 frame= 为准；读不到时用
            // 逐片段预计帧数兜底，不再恒报 -1
            val actualFrameCount = if (ffmpegFrameCount > 0) {
                ffmpegFrameCount
            } else {
                FfmpegCommandBuilder.expectedFrameCount(
                    normalizedSegments, effectiveFfmpegConfig.fps
                )
            }
            logger.i(
                "MediaProcessor",
                "管道转换成功，输出文件: ${outputFile.name}, 大小: ${outputFile.length()} bytes, " +
                    "帧数: $actualFrameCount"
            )
            return PipeResult(actualFrameCount, notices.toList())
        } catch (e: CancellationException) {
            // 取消不报成转换失败，向上抛由调用方按取消处理
            logger.i("MediaProcessor", "转换已取消")
            throw e
        } catch (e: VideoConverter.ConversionException) {
            throw e
        } catch (e: Exception) {
            if (cancelled || callerJob?.isActive == false) {
                throw CancellationException("转换已取消")
            }
            logger.e("MediaProcessor", "管道转换失败: ${e.message}", e)
            throw VideoConverter.ConversionException(
                "管道转换失败: ${e.message}",
                ConversionStage.GIF_GENERATION
            )
        } finally {
            // 只清自己的登记，不误清他人（单飞下本就唯一，此为防御）
            if (activeProcesses === myProcesses) {
                activeProcesses = emptyList()
            }
            // 确保子进程不残留：仍存活的 destroy 宽限后强杀
            val aliveProcesses = listOfNotNull(ffmpegProcess, gifskiProcess)
                .filter { runner.exitCodeOrNull(it) == null }
            if (aliveProcesses.isNotEmpty()) {
                runner.destroyAllAndWait(aliveProcesses)
            }
            // 关闭流以解除读取线程阻塞，线程均为 daemon 不拖住进程
            runner.safeClose(ffmpegProcess?.inputStream)
            runner.safeClose(ffmpegProcess?.errorStream)
            runner.safeClose(ffmpegProcess?.outputStream)
            runner.safeClose(gifskiProcess?.inputStream)
            runner.safeClose(gifskiProcess?.errorStream)
            runner.safeClose(gifskiProcess?.outputStream)
            readerThreads.forEach { runner.safeInterrupt(it) }

            // C-S2：失败/取消/校验不过时删除临时文件，已有最终文件保持不动
            if (!tempCommitted) {
                tempOutputFile?.let { temp ->
                    if (temp.exists() && !temp.delete()) {
                        logger.w("MediaProcessor", "删除临时输出文件失败: ${temp.name}")
                    }
                }
            }
            textPngFile?.let { png ->
                if (png.exists() && !png.delete()) {
                    logger.w("MediaProcessor", "删除文字临时 PNG 失败: ${png.name}")
                }
            }
            conversionRunning = false
            cancelled = false
            conversionMutex.unlock()
        }
    }


    private data class PipelineResult(
        val ffmpegExitCode: Int,
        val gifskiExitCode: Int,
        val frameCount: Long,
        val readerThreads: List<Thread>
    )

    /**
     * 单次管线执行：启动双进程、管道转发、进度解析、统一等待
     * （总超时+停滞检测）。进程登记经 [onProcesses] 回报编排层，
     * 供取消操作结束子进程；本函数不落盘、不判定成败语义，
     * 退出码交编排层（zscale 回退在此之上）。
     */
    private fun runPipeline(
        ffmpegCommandList: List<String>,
        gifskiCommandList: List<String>,
        nativeLibPath: String,
        totalDurationMs: Long,
        timeoutMs: Long,
        stallTimeoutMs: Long,
        callerJob: Job?,
        onProgress: ((Float) -> Unit)?,
        onProcesses: (List<Process>) -> Unit
    ): PipelineResult {
        val readerThreads = mutableListOf<Thread>()
        // 停滞检测活动时间：管道有数据或 ffmpeg 有进度输出即刷新
        val lastActivityNanos =
            java.util.concurrent.atomic.AtomicLong(System.nanoTime())
        // 启动前再查一次取消，避免登记前取消被漏掉
        throwIfCancelled(callerJob)
        val ffmpeg = runner.startProcess(ffmpegCommandList, nativeLibPath)
        // ffmpeg 已加 -nostdin，且立即关闭其 stdin，双保险防交互等待
        runner.safeClose(ffmpeg.outputStream)
        onProcesses(listOf(ffmpeg))
        throwIfCancelled(callerJob)

        val gifski = runner.startProcess(gifskiCommandList, nativeLibPath)
        onProcesses(listOf(ffmpeg, gifski))
        throwIfCancelled(callerJob)

        val ffmpegErrorTail = ProcessRunner.TailBuffer(ProcessRunner.MAX_TAIL_CHARS)
        val gifskiErrorTail = ProcessRunner.TailBuffer(ProcessRunner.MAX_TAIL_CHARS)
        val gifskiOutputTail = ProcessRunner.TailBuffer(ProcessRunner.MAX_TAIL_CHARS)

        // 管道：FFmpeg stdout（原始帧）-> Gifski stdin
        val pipeThread = Thread {
            try {
                val buffer = ByteArray(ProcessRunner.BUFFER_SIZE)
                var bytesRead: Int
                val inputStream = ffmpeg.inputStream
                val outputStream = gifski.outputStream
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    lastActivityNanos.set(System.nanoTime())
                    // 不逐块 flush（阶段6 S6）：管道流无缓冲层，
                    // flush 只多一次系统调用；关闭时 safeClose 保证送完
                    outputStream.write(buffer, 0, bytesRead)
                }
            } catch (e: IOException) {
                // gifski 先退出/被取消时写管道会 broken pipe，属预期路径
                logger.d("MediaProcessor", "管道传输结束: ${e.message}")
            } finally {
                runner.safeClose(gifski.outputStream)
            }
        }.apply {
            isDaemon = true
            name = "ffmpeg-gifski-pipe"
        }
        readerThreads.add(pipeThread)
        pipeThread.start()

        // 读取 FFmpeg stderr（进度 + 错误尾部）
        // 进度口径统一（阶段2）：onProgress 为整体 0.2~0.9，
        // 与 VideoConverter 的阶段进度同一标尺，不再双通道各说各话
        var lastProgress = 0.2f
        var ffmpegFrameCount = 0L
        readerThreads.add(
            runner.startLineReader("ffmpeg-stderr", ffmpeg.errorStream, ffmpegErrorTail) { line ->
                lastActivityNanos.set(System.nanoTime())
                // 解析 ffmpeg -progress 输出；只用 out_time_us（微秒）：
                // out_time_ms 在 FFmpeg 6 之前是“微秒误命名”，之后才是
                // 真毫秒，同名不同量纲，混用会让进度跳变
                if (line.startsWith("frame=")) {
                    line.substringAfter('=').trim().toLongOrNull()?.let { frames ->
                        if (frames > ffmpegFrameCount) ffmpegFrameCount = frames
                    }
                }
                if (line.startsWith("out_time_us=")) {
                    val micros = line.substringAfter('=').trim().toLongOrNull()
                    if (micros != null && totalDurationMs > 0) {
                        val percent = (0.2 + (micros / 1000.0 / totalDurationMs)
                            .coerceIn(0.0, 1.0) * 0.7).toFloat()
                        // 进度只增不减且节流，避免回调风暴/倒退
                        if (percent - lastProgress >= 0.01f) {
                            lastProgress = percent
                            reportProgress(onProgress, percent)
                        }
                    }
                }
            }
        )
        readerThreads.add(
            runner.startLineReader("gifski-stderr", gifski.errorStream, gifskiErrorTail, null)
        )
        // C-I1：gifski stdout 也必须 drain，否则其日志填满管道会死锁
        readerThreads.add(
            runner.startByteDrain("gifski-stdout", gifski.inputStream, gifskiOutputTail)
        )

        // C-I5：双进程统一轮询等待、统一总 deadline + 停滞检测；
        // 任一非零退出立即终止另一个，不再干等超时掩盖真实错误
        val (ffmpegExitCode, gifskiExitCode) = runner.waitForProcesses(
            ffmpeg, gifski, callerJob, timeoutMs,
            stallTimeoutMs = stallTimeoutMs,
            lastActivityNanos = { lastActivityNanos.get() }
        ) {
            reportProgress(onProgress, 0.9f)
        }

        // 进程已退出，读取线程应随流 EOF 结束；限时 join，尾部缓冲
        // 线程安全，即使个别线程未结束也可安全读取快照
        readerThreads.forEach { thread ->
            try {
                thread.join(ProcessRunner.THREAD_JOIN_TIMEOUT_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        // 等待期间被取消时进程退出码非零，这里先还原为取消语义
        throwIfCancelled(callerJob)

        // 子进程原始输出可能含容器元数据，成功时只记 DEBUG；
        // 失败时尾部脱敏后记 WARN（阶段6 G12），release 日志也能
        // 排查失败原因（旧版 release 全丢、只剩退出码）
        if (ffmpegErrorTail.isNotEmpty()) {
            logger.ffmpegOutput(ffmpegErrorTail.snapshot())
            if (ffmpegExitCode != 0) {
                logger.w(
                    "MediaProcessor",
                    "FFmpeg stderr 尾部（脱敏）: " +
                        Logger.sanitizeDiagnostic(ffmpegErrorTail.snapshot())
                )
            }
        }
        if (gifskiErrorTail.isNotEmpty()) {
            logger.d("MediaProcessor", "Gifski stderr: ${gifskiErrorTail.snapshot()}")
            if (gifskiExitCode != 0) {
                logger.w(
                    "MediaProcessor",
                    "Gifski stderr 尾部（脱敏）: " +
                        Logger.sanitizeDiagnostic(gifskiErrorTail.snapshot())
                )
            }
        }
        if (gifskiOutputTail.isNotEmpty()) {
            logger.d("MediaProcessor", "Gifski stdout: ${gifskiOutputTail.snapshot()}")
        }
        logger.i("MediaProcessor", "FFmpeg 退出码: $ffmpegExitCode")
        logger.i("MediaProcessor", "Gifski 退出码: $gifskiExitCode")
        return PipelineResult(
            ffmpegExitCode, gifskiExitCode, ffmpegFrameCount, readerThreads
        )
    }

    /** 已取消（标志或协程 Job）时抛 CancellationException。 */
    private fun throwIfCancelled(callerJob: Job?) {
        if (cancelled || callerJob?.isActive == false) {
            throw CancellationException("转换已取消")
        }
    }

    /** 进度回调异常不得杀死读取线程（否则 stderr 管道填满死锁）。 */
    private fun reportProgress(onProgress: ((Float) -> Unit)?, percent: Float) {
        try {
            onProgress?.invoke(percent)
        } catch (e: Exception) {
            logger.w("MediaProcessor", "进度回调异常，已忽略: ${e.message}")
        }
    }

    /**
     * 片段归一化：负值钳到 0、丢弃空片段、按起点排序、合并重叠/相邻片段。
     * 不修改调用方传入的 TimeRange 对象。
     */
    private fun normalizeSegments(raw: List<TimeRange>): List<TimeRange> {
        val cleaned = raw.mapNotNull { segment ->
            val start = segment.start.coerceAtLeast(0L)
            val end = segment.end.coerceAtLeast(0L)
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
        return merged
    }

    /**
     * 输入校验（C-I6）：命令经 ProcessBuilder 参数数组执行，无 shell 注入面，
     * 故不做路径字符黑名单/.. 检查（会误杀 [字幕组]、a$b、my..video.mp4
     * 等合法文件名），只校验文件存在、是普通文件、可读且非空。
     */
    private fun validateInputFile(path: String) {
        if (path.isBlank()) {
            throw VideoConverter.ConversionException(
                "输入文件路径不能为空",
                ConversionStage.VALIDATION
            )
        }
        val file = File(path)
        if (!file.isFile || !file.canRead()) {
            throw VideoConverter.ConversionException(
                "输入视频不存在或不可读",
                ConversionStage.VALIDATION
            )
        }
        if (file.length() <= 0L) {
            throw VideoConverter.ConversionException(
                "输入视频文件为空",
                ConversionStage.VALIDATION
            )
        }
    }

    /**
     * 输出校验：父目录不存在则创建并检查结果，须为可写目录；
     * 输入与输出规范化后相同则拦截，防止毁掉源文件。
     */
    private fun validateOutputFile(inputPath: String, outputPath: String): File {
        if (outputPath.isBlank()) {
            throw VideoConverter.ConversionException(
                "输出文件路径不能为空",
                ConversionStage.VALIDATION
            )
        }
        val outputFile = File(outputPath)
        val outputDir = outputFile.parentFile
        if (outputDir != null) {
            if (!outputDir.exists() && !outputDir.mkdirs()) {
                throw VideoConverter.ConversionException(
                    "无法创建输出目录",
                    ConversionStage.PREPARATION
                )
            }
            if (!outputDir.isDirectory || !outputDir.canWrite()) {
                throw VideoConverter.ConversionException(
                    "输出目录不可写",
                    ConversionStage.PREPARATION
                )
            }
        }
        val inputCanonical = runCatching { File(inputPath).canonicalPath }.getOrNull()
        val outputCanonical = runCatching { outputFile.canonicalPath }.getOrNull()
        if (inputCanonical != null && inputCanonical == outputCanonical) {
            throw VideoConverter.ConversionException(
                "输出文件不能与输入文件相同",
                ConversionStage.VALIDATION
            )
        }
        return outputFile
    }

    

}