package com.example.gifconverter.processor

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import java.util.Locale

/**
 * FFmpeg/Gifski 命令构造层（重构阶段2 自 MediaProcessor 迁出）：
 * 纯函数，入参只留 config/路径/尺寸，无 Context/Logger 依赖，
 * 命令快照单测（CommandBuilderTest）逐字钉住参数。
 */
object FfmpegCommandBuilder {

    /** GIF 规范允许的最小帧间隔为 1/100 秒 */
    private const val MAX_GIF_FPS = 50f

    /**
     * 构建 FFmpeg 命令：
     * 单片段时直接用 -vf；多片段时先用 trim + concat 拼接，再统一缩放/调色后输出 yuv4mpegpipe
     */
    internal fun buildFrameExtractCommandArray(
        ffmpegPath: String,
        inputPath: String,
        segments: List<TimeRange>,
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
