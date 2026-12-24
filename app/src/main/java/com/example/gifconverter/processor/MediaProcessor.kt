package com.example.gifconverter.processor

import android.content.Context
import com.example.gifconverter.BinaryManager
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.VideoConverter
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.TimeUnit

class MediaProcessor(
    private val context: Context,
    private val binaryManager: BinaryManager,
    private val logger: Logger
) {
    
    companion object {
        private const val BUFFER_SIZE = 8192
        private const val PIPE_TIMEOUT_MS = 5 * 60 * 1000L
        private const val THREAD_JOIN_TIMEOUT_MS = 1000L
        private const val COMMAND_TIMEOUT_MS = 5 * 60 * 1000L
        // GIF 规范允许的最小帧间隔为 1/100 秒
        private const val MAX_GIF_FPS = 50f
        // gifski 自身的宽度上限
        private const val MAX_GIF_WIDTH = 4096
    }

    // 当前正在运行的子进程，供取消操作主动结束
    @Volatile
    private var activeProcesses: List<Process> = emptyList()

    /**
     * 取消当前正在执行的转换，结束所有子进程
     */
    fun cancelConversion() {
        activeProcesses.forEach { process ->
            runCatching { process.destroy() }
        }
        activeProcesses = emptyList()
        logger.i("MediaProcessor", "已请求取消转换")
    }
    
    fun convertWithPipe(
        inputPath: String,
        outputPath: String,
        startTime: Int,
        duration: Int,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        segments: List<com.example.gifconverter.editor.TimeRange> = emptyList(),
        onProgress: ((Float) -> Unit)? = null
    ) {
        logger.i("MediaProcessor", "使用管道化 FFmpeg + Gifski 转换")
        
        validateFilePath(inputPath)
        validateFilePath(outputPath)
        
        val outputDir = File(outputPath).parentFile
        if (outputDir != null && !outputDir.exists()) {
            outputDir.mkdirs()
        }
        
        val ffmpegPath = binaryManager.getFfmpegPath()
        val gifskiPath = binaryManager.getGifskiPath()
        
        // 归一化片段：未提供片段时按 startTime/duration 生成单片段
        val normalizedSegments = if (segments.isNotEmpty()) {
            segments.filter { it.end > it.start }.sortedBy { it.start }
        } else {
            listOf(
                com.example.gifconverter.editor.TimeRange(
                    startTime.toLong() * 1000L,
                    (startTime.toLong() + duration.toLong()) * 1000L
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
        
        // 使用数组构建命令，避免字符串转义问题
        val ffmpegCommandList = buildFrameExtractCommandArray(ffmpegPath, inputPath, normalizedSegments, ffmpegConfig)
        val gifskiCommandList = buildGifskiCommandArray(gifskiPath, outputPath, gifskiConfig, ffmpegConfig, inputPath)
        
        logger.i("MediaProcessor", "FFmpeg 命令: ${ffmpegCommandList.joinToString(" ")}")
        logger.i("MediaProcessor", "Gifski 命令: ${gifskiCommandList.joinToString(" ")}")
        
        // 使用 ProcessBuilder 管道连接两个进程
        val nativeLibPath = context.applicationInfo.nativeLibraryDir
        
        var ffmpegProcess: Process? = null
        var gifskiProcess: Process? = null
        var pipeThread: Thread? = null
        var ffmpegErrorThread: Thread? = null
        var gifskiErrorThread: Thread? = null
        
        try {
            // 创建第一个进程（FFmpeg）
            val ffmpegProcessBuilder = ProcessBuilder(ffmpegCommandList)
            val ffmpegEnv = ffmpegProcessBuilder.environment()
            val existingLdPath = ffmpegEnv["LD_LIBRARY_PATH"] ?: ""
            val newLdPath = if (existingLdPath.isEmpty()) {
                nativeLibPath
            } else {
                "$nativeLibPath:$existingLdPath"
            }
            ffmpegEnv["LD_LIBRARY_PATH"] = newLdPath
            ffmpegEnv["LD_PRELOAD"] = ""
            
            ffmpegProcess = ffmpegProcessBuilder.start()
            
            // 创建第二个进程（Gifski）
            val gifskiProcessBuilder = ProcessBuilder(gifskiCommandList)
            val gifskiEnv = gifskiProcessBuilder.environment()
            val existingGifskiLdPath = gifskiEnv["LD_LIBRARY_PATH"] ?: ""
            val newGifskiLdPath = if (existingGifskiLdPath.isEmpty()) {
                nativeLibPath
            } else {
                "$nativeLibPath:$existingGifskiLdPath"
            }
            gifskiEnv["LD_LIBRARY_PATH"] = newGifskiLdPath
            gifskiEnv["LD_PRELOAD"] = ""
            
            gifskiProcess = gifskiProcessBuilder.start()
            activeProcesses = listOfNotNull(ffmpegProcess, gifskiProcess)
            
            val ffmpegErrorBuffer = StringBuilder()
            val gifskiOutputBuffer = StringBuilder()
            
            // 创建管道：FFmpeg 输出 -> Gifski 输入
            pipeThread = Thread {
                try {
                    val buffer = ByteArray(BUFFER_SIZE)
                    var bytesRead: Int
                    val inputStream = ffmpegProcess?.inputStream ?: return@Thread
                    val outputStream = gifskiProcess?.outputStream ?: return@Thread
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        outputStream.write(buffer, 0, bytesRead)
                        outputStream.flush()
                    }
                } catch (e: IOException) {
                    logger.e("MediaProcessor", "管道传输失败: ${e.message}", e)
                } finally {
                    try {
                        gifskiProcess?.outputStream?.close()
                    } catch (e: IOException) {
                    }
                }
            }
            pipeThread.start()
            
            // 读取 FFmpeg 错误输出
            ffmpegErrorThread = Thread {
                val reader = BufferedReader(InputStreamReader(ffmpegProcess?.errorStream ?: return@Thread))
                var lastProgress = 0f
                try {
                    while (true) {
                        val line = reader.readLine() ?: break
                        ffmpegErrorBuffer.append(line).append("\n")
                        // 解析 ffmpeg -progress 输出，FFmpeg 阶段占整体进度的 0~80%
                        // 只用 out_time_us（微秒）：out_time_ms 在 FFmpeg 6 之前是“微秒误命名”，
                        // 之后才是真毫秒，同名不同量纲，混用会让进度跳变
                        if (line.startsWith("out_time_us=")) {
                            val micros = line.substringAfter('=').trim().toLongOrNull()
                            if (micros != null && totalDurationMs > 0) {
                                val percent = ((micros / 1000.0 / totalDurationMs).coerceIn(0.0, 1.0) * 0.8).toFloat()
                                if (percent - lastProgress >= 0.01f) {
                                    lastProgress = percent
                                    onProgress?.invoke(percent)
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                } finally {
                    try {
                        reader.close()
                    } catch (e: IOException) {
                    }
                }
            }
            ffmpegErrorThread.start()
            
            // 读取 Gifski 输出
            gifskiErrorThread = Thread {
                val reader = BufferedReader(InputStreamReader(gifskiProcess?.errorStream ?: return@Thread))
                try {
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        gifskiOutputBuffer.append(line).append("\n")
                    }
                } catch (e: IOException) {
                } finally {
                    try {
                        reader.close()
                    } catch (e: IOException) {
                    }
                }
            }
            gifskiErrorThread.start()
            
            // 等待管道传输完成
            pipeThread.join(PIPE_TIMEOUT_MS)
            if (pipeThread.isAlive) {
                throw VideoConverter.ConversionException(
                    "管道传输超时",
                    ConversionStage.GIF_GENERATION
                )
            }
            
            // 等待进程完成（带超时，避免 gifski 卡死导致永久挂起）
            val ffmpegExitCode = waitForOrTimeout(ffmpegProcess, COMMAND_TIMEOUT_MS, "FFmpeg")
            onProgress?.invoke(0.85f)
            val gifskiExitCode = waitForOrTimeout(gifskiProcess, COMMAND_TIMEOUT_MS, "Gifski")
            
            // 等待错误读取线程
            ffmpegErrorThread.join(THREAD_JOIN_TIMEOUT_MS)
            gifskiErrorThread.join(THREAD_JOIN_TIMEOUT_MS)
            
            // 记录日志
            if (ffmpegErrorBuffer.isNotEmpty()) {
                logger.ffmpegOutput(ffmpegErrorBuffer.toString())
            }
            if (gifskiOutputBuffer.isNotEmpty()) {
                logger.i("MediaProcessor", "Gifski 输出: $gifskiOutputBuffer")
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
            
        } catch (e: Exception) {
            logger.e("MediaProcessor", "管道转换失败: ${e.message}", e)
            throw VideoConverter.ConversionException(
                "管道转换失败: ${e.message}",
                ConversionStage.GIF_GENERATION
            )
        } finally {
            activeProcesses = emptyList()
            // 确保所有资源被释放
            safeInterrupt(pipeThread)
            safeInterrupt(ffmpegErrorThread)
            safeInterrupt(gifskiErrorThread)
            
            safeDestroy(ffmpegProcess)
            safeDestroy(gifskiProcess)
            
            safeClose(ffmpegProcess?.inputStream)
            safeClose(ffmpegProcess?.errorStream)
            safeClose(ffmpegProcess?.outputStream)
            
            safeClose(gifskiProcess?.inputStream)
            safeClose(gifskiProcess?.errorStream)
            safeClose(gifskiProcess?.outputStream)
        }
        
        val outputFile = File(outputPath)
        if (!outputFile.exists()) {
            throw VideoConverter.ConversionException(
                "GIF生成失败，输出文件不存在: $outputPath",
                ConversionStage.GIF_GENERATION
            )
        }
        
        logger.i("MediaProcessor", "管道转换成功，输出文件: $outputPath, 大小: ${outputFile.length()} bytes")
    }

    /**
     * 构建 FFmpeg 命令：
     * 单片段时直接用 -vf；多片段时先用 trim + concat 拼接，再统一缩放/调色后输出 yuv4mpegpipe
     */
    private fun buildFrameExtractCommandArray(
        ffmpegPath: String,
        inputPath: String,
        segments: List<com.example.gifconverter.editor.TimeRange>,
        config: AppConfig.FFmpegConfig
    ): List<String> {
        if (segments.size <= 1) {
            val segment = segments.first()
            val filterGraph = buildBaseFilters(config, inputPath).joinToString(",")
            return listOf(
                ffmpegPath,
                "-y",
                "-ss", formatSeconds(segment.start),
                "-t", formatSeconds(segment.end - segment.start),
                "-progress", "pipe:2", "-nostats",
                // -threads 对 rawvideo 输出基本无效，真正影响滤镜并行的是下面两个参数
                "-filter_threads", config.threads.toString(),
                "-filter_complex_threads", config.threads.toString(),
                "-i", inputPath,
                "-an",
                "-vf", filterGraph,
                "-threads", config.threads.toString(),
                "-f", "yuv4mpegpipe",
                "-"
            )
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
        val tailFilters = buildBaseFilters(config, inputPath)
            .filterNot { it.startsWith("fps=") }
            .joinToString(",")
        graph.append("[cat]").append(tailFilters).append("[vout]")

        return listOf(
            ffmpegPath,
            "-y",
            "-ss", formatSeconds(earliest),
            "-t", formatSeconds(latest - earliest),
            "-progress", "pipe:2", "-nostats",
            "-filter_threads", config.threads.toString(),
            "-filter_complex_threads", config.threads.toString(),
            "-i", inputPath,
            "-an",
            "-filter_complex", graph.toString(),
            "-map", "[vout]",
            "-threads", config.threads.toString(),
            "-f", "yuv4mpegpipe",
            "-"
        )
    }

    private fun formatSeconds(ms: Long): String {
        return String.format(Locale.US, "%.3f", ms / 1000.0)
    }

    /**
     * 计算最终输出宽度（像素）。
     * 开启「原视频分辨率」时：输出宽度 = 源视频宽度 × 裁剪/比例裁剪后的可见宽占比；
     * 否则直接使用配置值。结果对齐偶数并钳制到合法范围（yuv420p 要求宽为偶数）。
     */
    private fun resolveOutputWidth(inputPath: String, config: AppConfig.FFmpegConfig): Int {
        val base = if (config.useOriginalResolution) {
            val dims = readSourceVideoSize(inputPath)
            if (dims != null) {
                val (srcW, srcH) = dims
                // 先按用户裁剪比例缩小可视区域
                var visibleW = srcW * (config.cropRight - config.cropLeft).coerceIn(0f, 1f)
                val visibleH = srcH * (config.cropBottom - config.cropTop).coerceIn(0f, 1f)
                // 再按宽高比裁剪：crop=w=min(iw, ih*ratioW/ratioH)
                if (config.aspectRatio != AppConfig.FFmpegConfig.AspectRatio.AUTO) {
                    val ratio = when (config.aspectRatio) {
                        AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 -> 16f / 9f
                        AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 -> 4f / 3f
                        AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 -> 1f
                        AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 -> 9f / 16f
                        AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 -> 3f / 4f
                        else -> visibleW / visibleH.coerceAtLeast(1f)
                    }
                    visibleW = minOf(visibleW, visibleH * ratio)
                }
                visibleW.toInt().coerceAtLeast(1)
            } else {
                config.resolution
            }
        } else {
            config.resolution
        }
        // 对齐偶数：位运算等价于 floor(base / 2) * 2
        val even = base and 1.inv()
        return even.coerceIn(1, MAX_GIF_WIDTH)
    }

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
            if (w <= 0 || h <= 0) null else w to h
        } catch (e: Exception) {
            logger.w("MediaProcessor", "读取源视频尺寸失败，回退到配置分辨率", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun buildGifskiCommandArray(
        gifskiPath: String,
        outputPath: String,
        gifskiConfig: AppConfig.GifskiConfig,
        ffmpegConfig: AppConfig.FFmpegConfig,
        inputPath: String
    ): List<String> {
        // GIF 播放速度：帧按 ffmpeg 的 fps 采样，gifski 的输出时间轴乘以速度倍率
        // GIF 帧间隔最小 1/100 秒，高于 50fps 会被播放器按 50fps 解释，这里直接钳制
        val effectiveFps = (ffmpegConfig.fps * gifskiConfig.speed).coerceAtMost(MAX_GIF_FPS)
        val fpsText = if (effectiveFps % 1f == 0f) {
            effectiveFps.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", effectiveFps)
        }
        // 传实际目标宽度：既绕开 gifski 默认 800px 上限，又避免目标宽度被静默截断
        val outputWidth = resolveOutputWidth(inputPath, ffmpegConfig)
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
        logger.i("MediaProcessor", "Gifski 输出宽度: $outputWidth, 帧率: $fpsText")
        return commandList
    }

    private fun buildBaseFilters(config: AppConfig.FFmpegConfig, inputPath: String): MutableList<String> {
        val filters = mutableListOf<String>()

        val userCrop = buildUserCropFilter(config)
        if (userCrop.isNotEmpty()) {
            filters.add(userCrop)
        } else if (config.aspectRatio != AppConfig.FFmpegConfig.AspectRatio.AUTO) {
            filters.add(buildCropFilter(config.aspectRatio))
        }

        filters.add("fps=${config.fps}:round=near")
        filters.add(buildScaleFilter(config, resolveOutputWidth(inputPath, config)))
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
            // deband 没有 threshold 位置参数，必须按 1thr~4thr 命名传入，否则会错位
            filters.add(
                "deband=1thr=${deband.threshold}:2thr=${deband.threshold}:" +
                    "3thr=${deband.threshold}:4thr=${deband.threshold}:" +
                    "range=${deband.range}:grain=${deband.grain}"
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

    private fun buildScaleFilter(config: AppConfig.FFmpegConfig, outputWidth: Int): String {
        val filterName = config.scaleAlgorithm.filterName
        // 不强制 in_range/out_range 转换：保持源本身的色彩范围，由 yuv4mpegpipe 头部
        // 透传范围信息，下游解码器按同样的假设还原，避免整条链路明暗被压偏
        val filter = "scale=w=$outputWidth:h=-2:flags=$filterName"
        logger.i("MediaProcessor", "构建缩放滤镜: $filter, 分辨率设置: $outputWidth")
        return filter
    }

    private fun buildCropFilter(aspectRatio: AppConfig.FFmpegConfig.AspectRatio): String {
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

    private fun buildUserCropFilter(config: AppConfig.FFmpegConfig): String {
        val cropLeft = config.cropLeft
        val cropTop = config.cropTop
        val cropRight = config.cropRight
        val cropBottom = config.cropBottom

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

    /**
     * 带超时等待进程结束，超时后强制结束进程并抛出异常
     */
    private fun waitForOrTimeout(process: Process?, timeoutMs: Long, name: String): Int {
        if (process == null) {
            throw VideoConverter.ConversionException("$name 进程未启动", ConversionStage.GIF_GENERATION)
        }
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            runCatching { process.destroy() }
            throw VideoConverter.ConversionException(
                "$name 执行超时（${timeoutMs / 1000}秒）",
                ConversionStage.GIF_GENERATION
            )
        }
        return process.exitValue()
    }

    private fun safeInterrupt(thread: Thread?) {
        try {
            thread?.interrupt()
        } catch (e: Exception) {
        }
    }
    
    private fun safeDestroy(process: Process?) {
        try {
            process?.destroy()
        } catch (e: Exception) {
        }
    }
    
    private fun safeClose(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (e: Exception) {
        }
    }

    private fun validateFilePath(path: String) {
        if (path.isBlank()) {
            throw VideoConverter.ConversionException(
                "文件路径不能为空",
                ConversionStage.VALIDATION
            )
        }
        
        val dangerousChars = charArrayOf(';', '|', '&', '`', '$', '<', '>', '?', '*', '[', ']', '{', '}', '\n', '\r', '\t', '\u0000')
        for (ch in dangerousChars) {
            if (path.contains(ch)) {
                logger.e("MediaProcessor", "路径包含危险字符: '$ch' in $path")
                throw VideoConverter.ConversionException(
                    "文件路径包含非法字符",
                    ConversionStage.VALIDATION
                )
            }
        }
        
        if (path.contains("..")) {
            logger.e("MediaProcessor", "路径包含目录遍历: $path")
            throw VideoConverter.ConversionException(
                "文件路径包含非法目录遍历",
                ConversionStage.VALIDATION
            )
        }
        
        val file = File(path)
        try {
            val canonicalPath = file.canonicalPath
            val normalizedPath = file.normalize().absolutePath
            
            if (canonicalPath != normalizedPath) {
                logger.w("MediaProcessor", "路径规范化不一致: $canonicalPath vs $normalizedPath")
            }
        } catch (e: Exception) {
            logger.w("MediaProcessor", "路径规范化检查失败: ${e.message}")
        }
    }
}