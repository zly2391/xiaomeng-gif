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

    /** 多输入截取的片段数上限：超过回退单输入 trim/concat，避免输入过多 */
    const val MAX_MULTI_INPUT_SEGMENTS = 16

    /**
     * 构建 FFmpeg 命令（阶段2 多输入）：
     * - 单片段：一组 -ss/-t 输入 + filter_complex，视频流统一显式 [0:V]
     *   （旧版无文字时走 -vf 隐式选最佳流，与多片段 [0:V] 首流不一致，
     *   现统一首流，快照已按新形态更新）；
     * - 多片段（≤[MAX_MULTI_INPUT_SEGMENTS]）：每片段一组 -ss/-t 输入，
     *   只解码保留片段，删掉的空隙零解码；各片段 setpts+fps 后 concat，
     *   再统一缩放/调色；
     * - 多片段超上限：回退旧单输入 trim/concat（空隙仍解码，保底通路）。
     * 文字 PNG 为最后一个输入，overlay 在全部色彩滤镜之后全程显示。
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
        // 构造层明确守卫（阶段6）：空片段是调用方错误，给可读异常，
        // 不再靠 segments.first() 抛 NoSuchElementException
        require(segments.isNotEmpty()) { "片段列表不能为空" }
        require(segments.all { it.end > it.start }) { "片段起止非法（end 须大于 start）" }
        val hasText = textOverlay != null && textPngPath != null
        // 降采样渲染的文字 PNG 先等比放大回全尺寸再 overlay，
        // 相对坐标定位与全尺寸渲染完全一致；文字输入序号随片段数变化
        fun textChain(textIndex: Int): String =
            if (hasText && textOverlayUpscale > 1.001f) {
                val factor = String.format(Locale.US, "%.4f", textOverlayUpscale)
                "[$textIndex:v]scale=iw*$factor:ih*$factor:flags=lanczos[txt];[base][txt]"
            } else {
                "[base][$textIndex:v]"
            }
        val head = listOf(
            ffmpegPath,
            "-nostdin", "-y",
            "-progress", "pipe:2", "-nostats",
            // -threads 对 rawvideo 输出基本无效，真正影响滤镜并行的是下面两个参数
            "-filter_threads", config.threads.toString(),
            "-filter_complex_threads", config.threads.toString()
        )
        val tail = listOf(
            "-an",
            "-threads", config.threads.toString(),
            "-f", "yuv4mpegpipe",
            "-"
        )
        val tailFilters = buildBaseFilters(config, outputWidth)
            .filterNot { it.startsWith("fps=") }
            .joinToString(",")

        if (segments.size == 1) {
            val segment = segments.first()
            val filterGraph = buildBaseFilters(config, outputWidth).joinToString(",")
            val command = mutableListOf<String>()
            command.addAll(head)
            command.addAll(
                listOf(
                    "-ss", formatSeconds(segment.start),
                    "-t", formatSeconds(segment.end - segment.start),
                    // 解码线程封顶（复核修复）：不设时解码器 auto 线程，
                    // 多输入下帧线程池倍增抢核/占内存
                    "-threads", config.threads.toString(),
                    "-i", inputPath
                )
            )
            if (hasText) {
                command.addAll(listOf("-i", textPngPath!!))
                command.addAll(
                    listOf(
                        "-filter_complex",
                        "[0:V]$filterGraph[base];" +
                            "${textChain(1)}${textOverlay!!.overlayFilter()}[vout]",
                        "-map", "[vout]"
                    )
                )
            } else {
                command.addAll(
                    listOf(
                        "-filter_complex", "[0:V]$filterGraph[vout]",
                        "-map", "[vout]"
                    )
                )
            }
            command.addAll(tail)
            return command
        }

        if (segments.size <= MAX_MULTI_INPUT_SEGMENTS) {
            // 多输入：每片段独立 -ss/-t 只解码保留部分；输入 seek 后
            // 时间戳归零由 setpts=PTS-STARTPTS 统一，fps 逐片段抽帧后 concat
            val graph = StringBuilder()
            segments.forEachIndexed { index, segment ->
                graph.append("[$index:V]setpts=PTS-STARTPTS,fps=${config.fps}:round=near[v$index];")
            }
            segments.indices.forEach { index -> graph.append("[v$index]") }
            graph.append("concat=n=${segments.size}:v=1:a=0[cat];")
            if (hasText) {
                graph.append("[cat]").append(tailFilters).append("[base];")
                graph.append(textChain(segments.size))
                    .append(textOverlay!!.overlayFilter()).append("[vout]")
            } else {
                graph.append("[cat]").append(tailFilters).append("[vout]")
            }
            val command = mutableListOf<String>()
            command.addAll(head)
            // 解码线程按片段数分摊：片段已并行解码，每路封顶避免倍增
            val decodeThreads = maxOf(1, config.threads / segments.size)
            segments.forEach { segment ->
                command.addAll(
                    listOf(
                        "-ss", formatSeconds(segment.start),
                        "-t", formatSeconds(segment.end - segment.start),
                        "-threads", decodeThreads.toString(),
                        "-i", inputPath
                    )
                )
            }
            if (hasText) {
                command.addAll(listOf("-i", textPngPath!!))
            }
            command.addAll(
                listOf(
                    "-filter_complex", graph.toString(),
                    "-map", "[vout]"
                )
            )
            command.addAll(tail)
            return command
        }

        // 片段过多回退：单输入从最早片段读起，trim/concat（旧通路保底）
        val earliest = segments.minOf { it.start }
        val latest = segments.maxOf { it.end }
        val graph = StringBuilder()
        segments.forEachIndexed { index, segment ->
            val startSec = formatSeconds(segment.start - earliest)
            val endSec = formatSeconds(segment.end - earliest)
            graph.append("[0:V]trim=start=$startSec:end=$endSec,setpts=PTS-STARTPTS,fps=${config.fps}:round=near[v$index];")
        }
        segments.indices.forEach { index -> graph.append("[v$index]") }
        graph.append("concat=n=${segments.size}:v=1:a=0[cat];")
        if (hasText) {
            graph.append("[cat]").append(tailFilters).append("[base];")
            graph.append(textChain(1)).append(textOverlay!!.overlayFilter())
                .append("[vout]")
        } else {
            graph.append("[cat]").append(tailFilters).append("[vout]")
        }
        val command = mutableListOf<String>()
        command.addAll(head)
        command.addAll(
            listOf(
                "-ss", formatSeconds(earliest),
                "-t", formatSeconds(latest - earliest),
                "-i", inputPath
            )
        )
        if (hasText) {
            command.addAll(listOf("-i", textPngPath!!))
        }
        command.addAll(
            listOf(
                "-filter_complex", graph.toString(),
                "-map", "[vout]"
            )
        )
        command.addAll(tail)
        return command
    }

    /**
     * 预计输出帧数（纯函数）：逐片段按 fps 抽帧取整后求和（至少 1 帧/片段），
     * 与多输入/trim 逐片段 fps 滤镜口径一致；抽样预估与进度共用此口径，
     * 不再用总时长一次取整（逐窗多算 0~1 帧的偏差来源）。
     */
    internal fun expectedFrameCount(segments: List<TimeRange>, fps: Int): Long {
        if (fps <= 0) return 0L
        return segments.sumOf { segment ->
            val durationMs = (segment.end - segment.start).coerceAtLeast(0L)
            // 半值向上取整（不用 round 的半值取偶，700ms@15fps=10.5 应为 11）
            kotlin.math.floor(durationMs.toDouble() * fps / 1000.0 + 0.5)
                .toLong().coerceAtLeast(if (durationMs > 0) 1L else 0L)
        }
    }

    /**
     * zscale 失败回退的对应 swscale 档（纯函数）：同名滤镜优先，
     * spline36/64 无 swscale 对应档回退 spline，point 回退 neighbor。
     * 非 zscale 档返回 null（无需回退）。
     */
    internal fun fallbackScaleAlgorithm(
        algorithm: AppConfig.FFmpegConfig.ScaleAlgorithm
    ): AppConfig.FFmpegConfig.ScaleAlgorithm? = when (algorithm) {
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE64 ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_LANCZOS ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE16 ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BICUBIC ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.BICUBIC
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.BILINEAR
        AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_POINT ->
            AppConfig.FFmpegConfig.ScaleAlgorithm.NEAREST
        else -> null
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
        // 降噪在调色前：先去噪再增强，避免调色把噪声放大后再降
        // （缩放前降噪解码量大、性能代价高，故仍在缩放后输出尺寸跑）
        if (config.filters.denoiseEnabled) {
            val denoise = config.filters.denoise
            // hqdn3d 把 0 当「按默认推导」（ls=0→4 等），滑杆 0 的
            // 用户语义是该通道近乎关闭，映射 0.01 避开推导；其余
            // 按空间 0-10/时域 0-15 钳制防御
            fun strength(value: Float, max: Float): String {
                val clamped = value.coerceIn(0f, max)
                return if (clamped <= 0f) "0.01" else clamped.toString()
            }
            filters.add(
                "hqdn3d=${strength(denoise.lumaSpatial, 10f)}:" +
                    "${strength(denoise.chromaSpatial, 10f)}:" +
                    "${strength(denoise.lumaTemporal, 15f)}:" +
                    strength(denoise.chromaTemporal, 15f)
            )
        }
        if (config.filters.colorAdjustEnabled) {
            val color = config.filters.colorAdjust
            filters.add("eq=brightness=${color.brightness}:contrast=${color.contrast}:saturation=${color.saturation}:gamma=${color.gamma}")
            if (color.hue != 0f) {
                filters.add("hue=h=${color.hue}")
            }
            if (color.gain != 1f) {
                filters.add("colorchannelmixer=rr=${color.gain}:gg=${color.gain}:bb=${color.gain}")
            }
        }
        if (config.filters.sharpenEnabled) {
            val sharpen = config.filters.sharpen
            filters.add("unsharp=${sharpen.lumaSizeX}:${sharpen.lumaSizeY}:${sharpen.lumaAmount}:${sharpen.chromaSizeX}:${sharpen.chromaSizeY}:${sharpen.chromaAmount}")
        }
        if (config.filters.debandEnabled) {
            val deband = config.filters.deband
            // deband 没有 threshold 位置参数，必须按 1thr~4thr 命名传入，否则会错位。
            // 参数钳制：threshold 钳到 ffmpeg deband 上限 0.5（滑杆范围已
            // 对齐 0-0.5，此为构造层防御），range 钳到 1-64、grain 钳到
            // 0-100；非有限值已在入口校验拦截。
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
                "crop=w=max(2\\,min(iw\\,ih*16/9)):h=max(2\\,min(ih\\,iw*9/16))"
            AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 ->
                "crop=w=max(2\\,min(iw\\,ih*4/3)):h=max(2\\,min(ih\\,iw*3/4))"
            AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 ->
                "crop=w=max(2\\,min(iw\\,ih)):h=max(2\\,min(iw\\,ih))"
            AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 ->
                "crop=w=max(2\\,min(iw\\,ih*9/16)):h=max(2\\,min(ih\\,iw*16/9))"
            AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 ->
                "crop=w=max(2\\,min(iw\\,ih*3/4)):h=max(2\\,min(ih\\,iw*4/3))"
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

        // 宽高按 2 对齐，避免 yuv420p 下奇数列宽导致编码异常（坐标为正值，floor 等价于截断）；
        // x/y 钳到 iw-2/ih-2（阶段6 G2b）：极小裁剪框贴右/下边时
        // floor(iw*left) 可等于 iw，crop 起点越界会让 FFmpeg 直接报错
        return "crop=w=max(2\\,floor(iw*$cropWidth/2)*2):h=max(2\\,floor(ih*$cropHeight/2)*2):" +
            "x=min(floor(iw*$cropX)\\,max(0\\,iw-2)):y=min(floor(ih*$cropY)\\,max(0\\,ih-2))"
    }
}
