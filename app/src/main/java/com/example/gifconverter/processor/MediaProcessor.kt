package com.example.gifconverter.processor

import android.content.Context
import android.os.Build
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
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class MediaProcessor(
    appContext: Context,
    private val binaryManager: BinaryManager,
    private val logger: Logger
) {

    // 只持有 applicationContext，避免长生命周期持有 Activity 造成泄漏
    private val context: Context = appContext.applicationContext

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val THREAD_JOIN_TIMEOUT_MS = 500L
        // 双进程统一总超时（不再管道/ffmpeg/gifski 各等 5 分钟叠加到约 15 分钟）
        private const val TOTAL_TIMEOUT_MS = 5 * 60 * 1000L
        private const val POLL_INTERVAL_MS = 50L
        // destroy 后等待进程退出的宽限，超时强杀
        private const val DESTROY_GRACE_MS = 2000L
        private const val FORCE_KILL_GRACE_MS = 1000L
        // stderr/stdout 只保留尾部，避免无上限累积 OOM
        private const val MAX_TAIL_CHARS = 64 * 1024
        // GIF 规范允许的最小帧间隔为 1/100 秒
        private const val MAX_GIF_FPS = 50f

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

        // ---- 命令构造纯函数（阶段1 安全网：自实例方法提为 companion internal，
        // 入参只留 config/路径/尺寸，无 Context/Logger 依赖，快照单测钉住参数；
        // 阶段2 再整体迁入 FfmpegCommandBuilder） ----

        /**
         * 构建 FFmpeg 命令：
         * 单片段时直接用 -vf；多片段时先用 trim + concat 拼接，再统一缩放/调色后输出 yuv4mpegpipe
         */
        internal fun buildFrameExtractCommandArray(
            ffmpegPath: String,
            inputPath: String,
            segments: List<com.example.gifconverter.editor.TimeRange>,
            config: AppConfig.FFmpegConfig,
            outputWidth: Int,
            textOverlay: TextOverlayConfig? = null,
            textPngPath: String? = null,
            textOverlayUpscale: Float = 1f
        ): List<String> {
            val hasText = textOverlay != null && textPngPath != null
            // 降采样渲染的文字 PNG 先等比放大回全尺寸再 overlay，
            // 相对坐标定位与全尺寸渲染完全一致
            val textChain = if (hasText && textOverlayUpscale > 1.001f) {
                val factor = String.format(Locale.US, "%.4f", textOverlayUpscale)
                "[1:v]scale=iw*$factor:ih*$factor:flags=lanczos[txt];[base][txt]"
            } else {
                "[base][1:v]"
            }
            if (segments.size <= 1) {
                val segment = segments.first()
                val filterGraph = buildBaseFilters(config, outputWidth).joinToString(",")
                val command = mutableListOf(
                    ffmpegPath,
                    "-nostdin", "-y",
                    "-ss", formatSeconds(segment.start),
                    "-t", formatSeconds(segment.end - segment.start),
                    "-progress", "pipe:2", "-nostats",
                    // -threads 对 rawvideo 输出基本无效，真正影响滤镜并行的是下面两个参数
                    "-filter_threads", config.threads.toString(),
                    "-filter_complex_threads", config.threads.toString(),
                    "-i", inputPath
                )
                if (hasText) {
                    // 单帧 PNG 第二输入；overlay 在全部色彩滤镜之后叠加，
                    // 文字颜色不被调色/降噪改变。eof_action=repeat 全程显示。
                    command.addAll(listOf("-i", textPngPath!!))
                    command.addAll(
                        listOf(
                            "-an",
                            "-filter_complex",
                            "[0:v]$filterGraph[base];" +
                                "$textChain${textOverlay!!.overlayFilter()}[vout]",
                            "-map", "[vout]"
                        )
                    )
                } else {
                    command.addAll(listOf("-an", "-vf", filterGraph))
                }
                command.addAll(
                    listOf(
                        "-threads", config.threads.toString(),
                        "-f", "yuv4mpegpipe",
                        "-"
                    )
                )
                return command
            }

            // 从最早片段开始读取，各片段时间相对于该起点
            val earliest = segments.minOf { it.start }
            val latest = segments.maxOf { it.end }

            val graph = StringBuilder()
            segments.forEachIndexed { index, segment ->
                val startSec = formatSeconds(segment.start - earliest)
                val endSec = formatSeconds(segment.end - earliest)
                graph.append("[0:v]trim=start=$startSec:end=$endSec,setpts=PTS-STARTPTS,fps=${config.fps}:round=near[v$index];")
            }
            segments.indices.forEach { index -> graph.append("[v$index]") }
            graph.append("concat=n=${segments.size}:v=1:a=0[cat];")
            val tailFilters = buildBaseFilters(config, outputWidth)
                .filterNot { it.startsWith("fps=") }
                .joinToString(",")
            if (hasText) {
                // concat 后统一叠加文字，全程显示；overlay 在色彩滤镜之后
                graph.append("[cat]").append(tailFilters).append("[base];")
                graph.append(textChain).append(textOverlay!!.overlayFilter())
                    .append("[vout]")
            } else {
                graph.append("[cat]").append(tailFilters).append("[vout]")
            }

            val command = mutableListOf(
                ffmpegPath,
                "-nostdin", "-y",
                "-ss", formatSeconds(earliest),
                "-t", formatSeconds(latest - earliest),
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", config.threads.toString(),
                "-filter_complex_threads", config.threads.toString(),
                "-i", inputPath
            )
            if (hasText) {
                command.addAll(listOf("-i", textPngPath!!))
            }
            command.addAll(
                listOf(
                    "-an",
                    "-filter_complex", graph.toString(),
                    "-map", "[vout]",
                    "-threads", config.threads.toString(),
                    "-f", "yuv4mpegpipe",
                    "-"
                )
            )
            return command
        }

        internal fun formatSeconds(ms: Long): String {
            return String.format(Locale.US, "%.3f", ms / 1000.0)
        }

        internal fun buildGifskiCommandArray(
            gifskiPath: String,
            outputPath: String,
            gifskiConfig: AppConfig.GifskiConfig,
            ffmpegConfig: AppConfig.FFmpegConfig,
            outputWidth: Int
        ): List<String> {
            // GIF 播放速度：帧按 ffmpeg 的 fps 采样，gifski 的输出时间轴乘以速度倍率
            // GIF 帧间隔最小 1/100 秒，高于 50fps 会被播放器按 50fps 解释，这里直接钳制
            val effectiveFps = (ffmpegConfig.fps * gifskiConfig.speed)
                .coerceIn(0.5f, MAX_GIF_FPS)
            val fpsText = if (effectiveFps % 1f == 0f) {
                effectiveFps.toInt().toString()
            } else {
                String.format(Locale.US, "%.2f", effectiveFps)
            }
            // 传与 FFmpeg 缩放相同的生效宽度：既绕开 gifski 默认 800px 上限，
            // 又避免目标宽度被静默截断
            val commandList = mutableListOf(
                gifskiPath,
                "--quality", gifskiConfig.quality.toString(),
                "--motion-quality", gifskiConfig.motionQuality.toString(),
                "--repeat", gifskiConfig.repeat.toString(),
                "--fps", fpsText,
                "--width", outputWidth.toString()
            )
            if (gifskiConfig.fastMode) {
                commandList.add("--fast")
            }
            // 有损压缩质量：低于 100 时才显式传入，越低体积越小、画质越差
            if (gifskiConfig.lossyQuality < 100) {
                commandList.add("--lossy-quality")
                commandList.add(gifskiConfig.lossyQuality.toString())
            }
            commandList.add("--output")
            commandList.add(outputPath)
            commandList.add("-")
            return commandList
        }

        internal fun buildBaseFilters(config: AppConfig.FFmpegConfig, outputWidth: Int): MutableList<String> {
            val filters = mutableListOf<String>()

            val userCrop = buildUserCropFilter(config)
            if (userCrop.isNotEmpty()) {
                filters.add(userCrop)
            } else if (config.aspectRatio != AppConfig.FFmpegConfig.AspectRatio.AUTO) {
                filters.add(buildCropFilter(config.aspectRatio))
            }

            filters.add("fps=${config.fps}:round=near")
            filters.add(buildScaleFilter(config, outputWidth))
            filters.add("setsar=1:1")
            config.filters.colorAdjust?.let { color ->
                filters.add("eq=brightness=${color.brightness}:contrast=${color.contrast}:saturation=${color.saturation}:gamma=${color.gamma}")
                if (color.hue != 0f) {
                    filters.add("hue=h=${color.hue}")
                }
                if (color.gain != 1f) {
                    filters.add("colorchannelmixer=rr=${color.gain}:gg=${color.gain}:bb=${color.gain}")
                }
            }
            config.filters.denoise?.let { denoise ->
                filters.add("hqdn3d=${denoise.lumaNoise}:${denoise.chromaNoise}:${denoise.lumaThreshold}:${denoise.chromaThreshold}")
            }
            config.filters.sharpen?.let { sharpen ->
                filters.add("unsharp=${sharpen.lumaSizeX}:${sharpen.lumaSizeY}:${sharpen.lumaAmount}:${sharpen.chromaSizeX}:${sharpen.chromaSizeY}:${sharpen.chromaAmount}")
            }
            config.filters.deband?.let { deband ->
                // deband 没有 threshold 位置参数，必须按 1thr~4thr 命名传入，否则会错位。
                // 参数钳制：threshold 钳到 ffmpeg deband 上限 0.5（设置页滑杆可到 1.0），
                // range 钳到 1-64、grain 钳到 0-100；非有限值已在入口校验拦截。
                val threshold = String.format(
                    Locale.US, "%.4f", deband.threshold.coerceIn(0f, 0.5f)
                )
                filters.add(
                    "deband=1thr=$threshold:2thr=$threshold:" +
                        "3thr=$threshold:4thr=$threshold:" +
                        "range=${deband.range.coerceIn(1, 64)}:" +
                        "grain=${deband.grain.coerceIn(0, 100)}"
                )
            }
            if (config.filters.gradfun) {
                filters.add(
                    "gradfun=" + String.format(Locale.US, "%.2f", config.filters.gradfunStrength) +
                        ":${config.filters.gradfunRadius}"
                )
            }
            return filters
        }

        internal fun buildScaleFilter(config: AppConfig.FFmpegConfig, outputWidth: Int): String {
            // 拼串在 AppConfig.buildScaleFilterString（纯函数可单测）：
            // zscale 档带抖动并锁定 range 透传，swscale 档保持原 flags 串
            val filter = AppConfig.buildScaleFilterString(
                config.scaleAlgorithm, config.zscaleDither, outputWidth
            )
            return filter
        }

        internal fun buildCropFilter(aspectRatio: AppConfig.FFmpegConfig.AspectRatio): String {
            // 用 min() 同时限制宽高，避免横屏/竖屏素材裁剪尺寸超过原图导致 ffmpeg 报错；
            // 表达式中的逗号需要转义，否则会被当作滤镜分隔符
            return when (aspectRatio) {
                AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 ->
                    "crop=w=min(iw\\,ih*16/9):h=min(ih\\,iw*9/16)"
                AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 ->
                    "crop=w=min(iw\\,ih*4/3):h=min(ih\\,iw*3/4)"
                AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 ->
                    "crop=w=min(iw\\,ih):h=min(iw\\,ih)"
                AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 ->
                    "crop=w=min(iw\\,ih*9/16):h=min(ih\\,iw*16/9)"
                AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 ->
                    "crop=w=min(iw\\,ih*3/4):h=min(ih\\,iw*4/3)"
                else -> ""
            }
        }

        internal fun buildUserCropFilter(config: AppConfig.FFmpegConfig): String {
            // 入口校验已拦截非有限/顺序颠倒的裁剪，这里再钳制到 0-1 做防御
            val cropLeft = config.cropLeft.coerceIn(0f, 1f)
            val cropTop = config.cropTop.coerceIn(0f, 1f)
            val cropRight = config.cropRight.coerceIn(0f, 1f)
            val cropBottom = config.cropBottom.coerceIn(0f, 1f)
            if (cropRight <= cropLeft || cropBottom <= cropTop) {
                return ""
            }

            if (cropLeft <= 0.001f && cropTop <= 0.001f && cropRight >= 0.999f && cropBottom >= 0.999f) {
                return ""
            }

            val cropWidth = String.format(Locale.US, "%.6f", cropRight - cropLeft)
            val cropHeight = String.format(Locale.US, "%.6f", cropBottom - cropTop)
            val cropX = String.format(Locale.US, "%.6f", cropLeft)
            val cropY = String.format(Locale.US, "%.6f", cropTop)

            // 宽高按 2 对齐，避免 yuv420p 下奇数列宽导致编码异常（坐标为正值，floor 等价于截断）
            return "crop=w=floor(iw*$cropWidth/2)*2:h=floor(ih*$cropHeight/2)*2:" +
                "x=floor(iw*$cropX):y=floor(ih*$cropY)"
        }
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
                if (!awaitAllExitQuietly(processes, DESTROY_GRACE_MS)) {
                    processes.forEach { process -> forceDestroy(process) }
                    awaitAllExitQuietly(processes, FORCE_KILL_GRACE_MS)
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
        startTime: Int,
        duration: Int,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        segments: List<TimeRange> = emptyList(),
        textOverlay: TextOverlayConfig? = null,
        onProgress: ((Float) -> Unit)? = null,
        // 总超时：正式转换默认 5 分钟；抽样预估传更短上限，超时即放弃回退粗估
        timeoutMs: Long = TOTAL_TIMEOUT_MS
    ) {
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

        try {
            throwIfCancelled(callerJob)
            logger.i("MediaProcessor", "使用管道化 FFmpeg + Gifski 转换")

            // C-I7：转换入口真正执行配置校验（含 NaN/Infinity、deband、crop）
            val configErrors = AppConfig(ffmpegConfig, gifskiConfig).validate()
            if (configErrors.isNotEmpty()) {
                throw VideoConverter.ConversionException(
                    "转换参数无效: ${configErrors.joinToString("；")}",
                    ConversionStage.VALIDATION
                )
            }

            validateInputFile(inputPath)

            // 极致画质：按源帧率整除选取输出帧率，ffmpeg 抽帧与 gifski
            // 时间轴必须用同一个生效值，故在此统一解析后替换配置
            val effectiveFfmpegConfig = if (ffmpegConfig.autoFpsFromSource) {
                val sourceFps = readSourceFps(inputPath)
                val chosen = AppConfig.divisorFps(sourceFps)
                logger.i(
                    "MediaProcessor",
                    "极致画质帧率: 源帧率=${sourceFps ?: "未知"}, 输出帧率=$chosen"
                )
                ffmpegConfig.copy(fps = chosen)
            } else {
                ffmpegConfig
            }
            // autoFps 生效帧率已解析：按生效值复检帧率×速度，
            // 超限明确报错（界面可感知），不再在 gifski 命令里静默钳速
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
            val sourceSize = readSourceVideoSize(inputPath)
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

            // 归一化片段：未提供片段时按 startTime/duration 生成单片段；
            // 负值钳到 0、排序并合并重叠，避免 trim 区间非法或重复编码
            val normalizedSegments = if (segments.isNotEmpty()) {
                normalizeSegments(segments)
            } else {
                if (startTime < 0 || duration <= 0) {
                    throw VideoConverter.ConversionException(
                        "片段时间无效",
                        ConversionStage.VALIDATION
                    )
                }
                normalizeSegments(
                    listOf(
                        TimeRange(
                            startTime.toLong() * 1000L,
                            (startTime.toLong() + duration.toLong()) * 1000L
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
                    activeText, widthResolution.effectiveWidth, png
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
            val ffmpegCommandList = buildFrameExtractCommandArray(
                ffmpegPath, inputPath, normalizedSegments,
                effectiveFfmpegConfig, widthResolution.effectiveWidth,
                activeText, textPngFile?.absolutePath, textOverlayUpscale
            )
            val gifskiCommandList = buildGifskiCommandArray(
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

            // 启动前再查一次取消，避免登记前取消被漏掉
            throwIfCancelled(callerJob)
            val ffmpeg = startProcess(ffmpegCommandList, nativeLibPath)
            ffmpegProcess = ffmpeg
            // ffmpeg 已加 -nostdin，且立即关闭其 stdin，双保险防交互等待
            safeClose(ffmpeg.outputStream)
            myProcesses = listOf(ffmpeg)
            activeProcesses = myProcesses
            throwIfCancelled(callerJob)

            val gifski = startProcess(gifskiCommandList, nativeLibPath)
            gifskiProcess = gifski
            myProcesses = listOf(ffmpeg, gifski)
            activeProcesses = myProcesses
            throwIfCancelled(callerJob)

            val ffmpegErrorTail = TailBuffer(MAX_TAIL_CHARS)
            val gifskiErrorTail = TailBuffer(MAX_TAIL_CHARS)
            val gifskiOutputTail = TailBuffer(MAX_TAIL_CHARS)

            // 管道：FFmpeg stdout（原始帧）-> Gifski stdin
            val pipeThread = Thread {
                try {
                    val buffer = ByteArray(BUFFER_SIZE)
                    var bytesRead: Int
                    val inputStream = ffmpeg.inputStream
                    val outputStream = gifski.outputStream
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        outputStream.write(buffer, 0, bytesRead)
                        outputStream.flush()
                    }
                } catch (e: IOException) {
                    // gifski 先退出/被取消时写管道会 broken pipe，属预期路径
                    logger.d("MediaProcessor", "管道传输结束: ${e.message}")
                } finally {
                    safeClose(gifski.outputStream)
                }
            }.apply {
                isDaemon = true
                name = "ffmpeg-gifski-pipe"
            }
            readerThreads.add(pipeThread)
            pipeThread.start()

            // 读取 FFmpeg stderr（进度 + 错误尾部）
            var lastProgress = 0f
            readerThreads.add(
                startLineReader("ffmpeg-stderr", ffmpeg.errorStream, ffmpegErrorTail) { line ->
                    // 解析 ffmpeg -progress 输出，FFmpeg 阶段占整体进度的 0~80%
                    // 只用 out_time_us（微秒）：out_time_ms 在 FFmpeg 6 之前是“微秒误命名”，
                    // 之后才是真毫秒，同名不同量纲，混用会让进度跳变
                    if (line.startsWith("out_time_us=")) {
                        val micros = line.substringAfter('=').trim().toLongOrNull()
                        if (micros != null && totalDurationMs > 0) {
                            val percent =
                                ((micros / 1000.0 / totalDurationMs).coerceIn(0.0, 1.0) * 0.8).toFloat()
                            // 进度只增不减且节流，避免回调风暴/倒退
                            if (percent - lastProgress >= 0.01f) {
                                lastProgress = percent
                                reportProgress(onProgress, percent)
                            }
                        }
                    }
                }
            )

            // 读取 Gifski stderr
            readerThreads.add(
                startLineReader("gifski-stderr", gifski.errorStream, gifskiErrorTail, null)
            )

            // C-I1：gifski stdout 也必须 drain，否则其日志填满管道会死锁
            readerThreads.add(
                startByteDrain("gifski-stdout", gifski.inputStream, gifskiOutputTail)
            )

            // C-I5：双进程统一轮询等待、统一总 deadline；
            // 任一非零退出立即终止另一个，不再干等超时掩盖真实错误
            val (ffmpegExitCode, gifskiExitCode) = waitForProcesses(
                ffmpeg, gifski, callerJob, timeoutMs
            ) {
                reportProgress(onProgress, 0.85f)
            }

            // 进程已退出，读取线程应随流 EOF 结束；限时 join，尾部缓冲线程安全，
            // 即使个别线程未结束也可安全读取快照
            readerThreads.forEach { thread ->
                try {
                    thread.join(THREAD_JOIN_TIMEOUT_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }

            // 等待期间被取消时进程退出码非零，这里先还原为取消语义
            throwIfCancelled(callerJob)

            // 子进程原始输出可能含容器元数据，只记 DEBUG
            if (ffmpegErrorTail.isNotEmpty()) {
                logger.ffmpegOutput(ffmpegErrorTail.snapshot())
            }
            if (gifskiErrorTail.isNotEmpty()) {
                logger.d("MediaProcessor", "Gifski stderr: ${gifskiErrorTail.snapshot()}")
            }
            if (gifskiOutputTail.isNotEmpty()) {
                logger.d("MediaProcessor", "Gifski stdout: ${gifskiOutputTail.snapshot()}")
            }

            logger.i("MediaProcessor", "FFmpeg 退出码: $ffmpegExitCode")
            logger.i("MediaProcessor", "Gifski 退出码: $gifskiExitCode")

            if (ffmpegExitCode != 0) {
                throw VideoConverter.ConversionException(
                    "FFmpeg 执行失败，退出码: $ffmpegExitCode",
                    ConversionStage.FRAME_EXTRACTION
                )
            }
            if (gifskiExitCode != 0) {
                throw VideoConverter.ConversionException(
                    "Gifski 执行失败，退出码: $gifskiExitCode",
                    ConversionStage.GIF_GENERATION
                )
            }

            // 落盘前最后确认未被取消，取消则不覆盖已有最终文件
            throwIfCancelled(callerJob)

            // C-S2：退出码为 0 还不够，临时文件须非空且带合法 GIF 文件头才落盘；
            // 空文件/截断文件在此报错，不会报成功，也不会覆盖已有最终文件。
            if (!isValidGifFile(tempFile)) {
                throw VideoConverter.ConversionException(
                    "GIF生成失败，输出文件无效（不存在、为空或文件头不正确）",
                    ConversionStage.GIF_GENERATION
                )
            }
            commitTempOutput(tempFile, outputFile)
            tempCommitted = true

            // 落盘前已校验临时文件（非空 + GIF 文件头），此处再确认最终文件非空
            if (!outputFile.exists() || outputFile.length() <= 0L) {
                throw VideoConverter.ConversionException(
                    "GIF生成失败，输出文件不存在或为空",
                    ConversionStage.GIF_GENERATION
                )
            }

            logger.i(
                "MediaProcessor",
                "管道转换成功，输出文件: ${outputFile.name}, 大小: ${outputFile.length()} bytes"
            )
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
                .filter { exitCodeOrNull(it) == null }
            if (aliveProcesses.isNotEmpty()) {
                destroyAllAndWait(aliveProcesses)
            }
            // 关闭流以解除读取线程阻塞，线程均为 daemon 不拖住进程
            safeClose(ffmpegProcess?.inputStream)
            safeClose(ffmpegProcess?.errorStream)
            safeClose(ffmpegProcess?.outputStream)
            safeClose(gifskiProcess?.inputStream)
            safeClose(gifskiProcess?.errorStream)
            safeClose(gifskiProcess?.outputStream)
            readerThreads.forEach { safeInterrupt(it) }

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

    private fun startProcess(command: List<String>, nativeLibPath: String): Process {
        val processBuilder = ProcessBuilder(command)
        val env = processBuilder.environment()
        val existingLdPath = env["LD_LIBRARY_PATH"] ?: ""
        env["LD_LIBRARY_PATH"] = if (existingLdPath.isEmpty()) {
            nativeLibPath
        } else {
            "$nativeLibPath:$existingLdPath"
        }
        env["LD_PRELOAD"] = ""
        return processBuilder.start()
    }

    /**
     * 按行读取子进程输出到尾部缓冲；onLine 回调（进度解析）异常被隔离，
     * 不得中断 drain。线程为 daemon 并命名，便于排查。
     */
    private fun startLineReader(
        name: String,
        stream: InputStream,
        tail: TailBuffer,
        onLine: ((String) -> Unit)?
    ): Thread {
        val thread = Thread {
            val reader = BufferedReader(InputStreamReader(stream))
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    tail.appendLine(line)
                    try {
                        onLine?.invoke(line)
                    } catch (e: Exception) {
                        logger.w("MediaProcessor", "输出行处理异常，已忽略: ${e.message}")
                    }
                }
            } catch (e: IOException) {
                // 进程被结束/流被关闭时属预期路径
            } finally {
                safeClose(reader)
            }
        }.apply {
            isDaemon = true
            this.name = name
        }
        thread.start()
        return thread
    }

    /** 按字节 drain 子进程输出（不假设行结构），只保留尾部文本。 */
    private fun startByteDrain(name: String, stream: InputStream, tail: TailBuffer): Thread {
        val thread = Thread {
            val buffer = ByteArray(BUFFER_SIZE)
            try {
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        tail.appendText(String(buffer, 0, read, Charsets.UTF_8))
                    }
                }
            } catch (e: IOException) {
                // 进程被结束/流被关闭时属预期路径
            } finally {
                safeClose(stream)
            }
        }.apply {
            isDaemon = true
            this.name = name
        }
        thread.start()
        return thread
    }

    /**
     * 双进程轮询等待（C-I2/C-I5）：
     * - 统一总 deadline，不叠加；
     * - 任一进程非零退出立即 destroy 另一个，宽限后强杀，仍不退出则放弃等待；
     * - 取消标志/协程取消/线程中断均能打断等待，结束子进程后抛
     *   CancellationException，中断标志不被吞。
     * @return ffmpeg 与 gifski 的退出码（被放弃等待的进程记 -1）
     */
    private fun waitForProcesses(
        ffmpegProcess: Process,
        gifskiProcess: Process,
        callerJob: Job?,
        timeoutMs: Long,
        onFfmpegDone: () -> Unit
    ): Pair<Int, Int> {
        val deadlineNanos =
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var ffmpegExit: Int? = null
        var gifskiExit: Int? = null
        var survivorDeadlineNanos: Long? = null
        var forceKillSent = false

        while (ffmpegExit == null || gifskiExit == null) {
            if (cancelled || callerJob?.isActive == false) {
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw CancellationException("转换已取消")
            }
            val now = System.nanoTime()
            if (now >= deadlineNanos) {
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw VideoConverter.ConversionException(
                    "转换超时（${timeoutMs / 1000}秒）",
                    ConversionStage.GIF_GENERATION
                )
            }

            if (ffmpegExit == null) {
                ffmpegExit = exitCodeOrNull(ffmpegProcess)
                if (ffmpegExit != null) {
                    if (ffmpegExit == 0) {
                        runCatching { onFfmpegDone() }
                    } else if (gifskiExit == null && survivorDeadlineNanos == null) {
                        // ffmpeg 已失败，gifski 无帧可收，立即终止而不是干等
                        runCatching { gifskiProcess.destroy() }
                        survivorDeadlineNanos =
                            now + TimeUnit.MILLISECONDS.toNanos(DESTROY_GRACE_MS)
                    }
                }
            }
            if (gifskiExit == null) {
                gifskiExit = exitCodeOrNull(gifskiProcess)
                if (gifskiExit != null && gifskiExit != 0 &&
                    ffmpegExit == null && survivorDeadlineNanos == null
                ) {
                    // gifski 已失败，ffmpeg 继续写管道只会阻塞/破裂，立即终止
                    runCatching { ffmpegProcess.destroy() }
                    survivorDeadlineNanos =
                        now + TimeUnit.MILLISECONDS.toNanos(DESTROY_GRACE_MS)
                }
            }
            if (ffmpegExit != null && gifskiExit != null) {
                break
            }

            val survivorDeadline = survivorDeadlineNanos
            if (survivorDeadline != null && now >= survivorDeadline) {
                if (!forceKillSent) {
                    listOf(ffmpegProcess, gifskiProcess)
                        .filter { exitCodeOrNull(it) == null }
                        .forEach { forceDestroy(it) }
                    forceKillSent = true
                    survivorDeadlineNanos =
                        now + TimeUnit.MILLISECONDS.toNanos(FORCE_KILL_GRACE_MS)
                } else {
                    // 强杀后仍不退出：放弃等待（finally 还会再尝试结束），
                    // 不让真实错误被无限等待掩盖
                    logger.w("MediaProcessor", "子进程强杀后仍未退出，放弃等待")
                    if (ffmpegExit == null) ffmpegExit = -1
                    if (gifskiExit == null) gifskiExit = -1
                    break
                }
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                // 恢复中断标志，并结束子进程，避免留下孤儿进程
                Thread.currentThread().interrupt()
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw CancellationException("转换等待被中断")
            }
        }
        return (ffmpegExit ?: -1) to (gifskiExit ?: -1)
    }

    /** 进程已退出返回退出码，未退出返回 null（兼容 API 21，不用 isAlive/waitFor 超时版）。 */
    private fun exitCodeOrNull(process: Process): Int? {
        return try {
            process.exitValue()
        } catch (e: IllegalThreadStateException) {
            null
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

    /**
     * 线程安全的尾部缓冲：只保留最后 maxChars 字符，
     * 读取线程追加、主线程取快照互不干扰，也不会无上限增长 OOM。
     */
    private class TailBuffer(private val maxChars: Int) {
        private val buffer = StringBuilder()

        @Synchronized
        fun appendLine(line: String) {
            buffer.append(line).append('\n')
            trimIfNeeded()
        }

        @Synchronized
        fun appendText(text: String) {
            buffer.append(text)
            trimIfNeeded()
        }

        private fun trimIfNeeded() {
            // 超过上限两倍才裁剪，避免每行都做大块 memmove
            if (buffer.length > maxChars * 2) {
                buffer.delete(0, buffer.length - maxChars)
            }
        }

        @Synchronized
        fun snapshot(): String = buffer.toString()

        @Synchronized
        fun isNotEmpty(): Boolean = buffer.isNotEmpty()
    }

    /**
     * 读取源视频显示尺寸：元数据宽高是编码尺寸，90/270 度旋转时与
     * FFmpeg 自动旋转后的画面宽高互换，这里按旋转角换算成显示尺寸，
     * 否则竖拍视频的源宽上限会算错。读不到返回 null（回退设置宽度）。
     */
    private fun readSourceVideoSize(inputPath: String): Pair<Int, Int>? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputPath)
            val w = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: return null
            val h = retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) {
                null
            } else {
                val rotation = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                )?.toIntOrNull() ?: 0
                if (rotation % 180 != 0) h to w else w to h
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取源视频尺寸失败，回退到设置宽度", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 读取源视频帧率：优先 MediaExtractor 轨道格式的 KEY_FRAME_RATE，
     * 其次 MediaMetadataRetriever 的捕获帧率；都读不到返回 null（回退 15）。
     */
    /** 读取源帧率（抽样预估算总帧数用，与转换入口 autoFps 解析同一口径） */
    fun readSourceFps(inputPath: String): Float? {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(inputPath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                if (format.containsKey(android.media.MediaFormat.KEY_FRAME_RATE)) {
                    val fps = format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE)
                    if (fps > 0) return fps.toFloat()
                }
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "MediaExtractor 读取源帧率失败，尝试元数据", e)
        } finally {
            runCatching { extractor.release() }
        }
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(inputPath)
            retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE
            )?.toFloatOrNull()?.takeIf { it > 0f }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取源帧率失败，回退默认帧率", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 并行结束一组进程：先全部 destroy，宽限后对仍存活者强杀再等一轮。
     * 强杀 destroyForcibly 是 API 26+，低版本回退为再次 destroy 并轮询等待
     * （C-S1 兼容，不调用 API 26+ 的 waitFor(timeout, TimeUnit)）。
     */
    private fun destroyAllAndWait(processes: List<Process>) {
        val alive = processes.filter { exitCodeOrNull(it) == null }
        if (alive.isEmpty()) {
            return
        }
        alive.forEach { process -> runCatching { process.destroy() } }
        if (awaitAllExitQuietly(alive, DESTROY_GRACE_MS)) {
            return
        }
        alive.filter { exitCodeOrNull(it) == null }
            .forEach { process -> forceDestroy(process) }
        if (!awaitAllExitQuietly(alive, FORCE_KILL_GRACE_MS)) {
            logger.w("MediaProcessor", "进程在 destroy 后仍未退出")
        }
    }

    /** 强杀进程：API 26+ 用 destroyForcibly，低版本只能再次 destroy。 */
    private fun forceDestroy(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { process.destroyForcibly() }
        } else {
            runCatching { process.destroy() }
        }
    }

    /** 等待一组进程全部退出，超时返回 false；不吞中断标志。 */
    private fun awaitAllExitQuietly(processes: List<Process>, timeoutMs: Long): Boolean {
        var restoreInterrupt = Thread.interrupted()
        try {
            val deadlineNanos =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                if (processes.all { exitCodeOrNull(it) != null }) {
                    return true
                }
                val remainingMs =
                    TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) {
                    return processes.all { exitCodeOrNull(it) != null }
                }
                try {
                    Thread.sleep(minOf(POLL_INTERVAL_MS, remainingMs))
                } catch (e: InterruptedException) {
                    restoreInterrupt = true
                    return processes.all { exitCodeOrNull(it) != null }
                }
            }
        } finally {
            if (restoreInterrupt) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /**
     * C-S2：校验临时输出是否为非空的合法 GIF（前 6 字节为 GIF87a 或 GIF89a）。
     */
    private fun isValidGifFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 0L) {
            return false
        }
        val header = ByteArray(6)
        var read = 0
        try {
            FileInputStream(file).use { input ->
                while (read < header.size) {
                    val n = input.read(header, read, header.size - read)
                    if (n < 0) break
                    read += n
                }
            }
        } catch (e: IOException) {
            logger.w("MediaProcessor", "读取输出文件头失败: ${e.message}", e)
            return false
        }
        if (read < header.size) {
            return false
        }
        val magic = String(header, Charsets.US_ASCII)
        return magic == "GIF87a" || magic == "GIF89a"
    }

    /**
     * C-S2：将已校验的临时文件落盘到最终位置。
     * 同目录优先 rename（同一文件系统内完成，可覆盖已有文件）；
     * rename 失败时 copy + delete 兜底，复制后核对长度再删临时文件。
     */
    private fun commitTempOutput(tempFile: File, outputFile: File) {
        if (tempFile.renameTo(outputFile)) {
            return
        }
        logger.w("MediaProcessor", "临时文件 rename 失败，改用复制落盘: ${tempFile.name}")
        val expectedLength = tempFile.length()
        tempFile.inputStream().use { input ->
            outputFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (outputFile.length() != expectedLength || !isValidGifFile(outputFile)) {
            throw VideoConverter.ConversionException(
                "GIF落盘失败，复制后校验不通过",
                ConversionStage.GIF_GENERATION
            )
        }
        if (!tempFile.delete()) {
            logger.w("MediaProcessor", "删除临时输出文件失败: ${tempFile.name}")
        }
    }

    private fun safeInterrupt(thread: Thread?) {
        try {
            thread?.interrupt()
        } catch (e: Exception) {
        }
    }
    
    private fun safeClose(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (e: Exception) {
        }
    }

}