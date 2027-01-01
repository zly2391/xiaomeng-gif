package com.example.gifconverter.processor

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.settings.SettingsParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 命令构造快照测试（重构阶段1 安全网）：逐字钉住 FFmpeg/Gifski 命令数组，
 * 阶段2 已切多输入+流选择统一，快照按新形态更新（变更理由见各测试注释）。
 * 断言的是当前真实行为（特征测试），现状瑕疵只记录不修。
 */
class CommandBuilderTest {

    private val ffmpeg = "/data/app/libffmpeg.so"
    private val gifski = "/data/app/libgifski.so"
    private val input = "/data/cache/input.mp4"

    private fun defaultBaseGraph(width: Int = 480): String =
        "fps=15:round=near," +
            "zscale=w=$width:h=-2:filter=spline36:dither=none:rangein=input:range=input," +
            "setsar=1:1,gradfun=1.20:10"

    // ---- FFmpeg 单片段 ----

    @Test
    fun singleSegmentDefaultConfigExactCommand() {
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(1_000, 6_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480
        )
        assertEquals(
            listOf(
                ffmpeg, "-nostdin", "-y",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-ss", "1.000", "-t", "5.000",
                "-threads", "4", "-i", input,
                "-filter_complex", "[0:V]${defaultBaseGraph()}[vout]",
                "-map", "[vout]",
                "-an", "-threads", "4", "-f", "yuv4mpegpipe", "-"
            ),
            command
        )
    }

    @Test
    fun singleSegmentFromZeroWithCustomThreadsAndFps() {
        val config = AppConfig.FFmpegConfig(fps = 24, threads = 8)
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 2_500)), config, outputWidth = 640
        )
        assertEquals("0.000", command[command.indexOf("-ss") + 1])
        assertEquals("2.500", command[command.indexOf("-t") + 1])
        assertEquals("8", command[command.indexOf("-filter_threads") + 1])
        assertEquals("8", command[command.indexOf("-filter_complex_threads") + 1])
        assertEquals("8", command[command.indexOf("-threads") + 1])
        // 阶段2：单片段也走 filter_complex 显式 [0:V]，与多片段流选择统一
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.startsWith("[0:V]fps=24:round=near,"))
        assertTrue(graph.contains("zscale=w=640:"))
    }

    @Test
    fun formatSecondsUsesMillisPrecisionAndUsLocale() {
        assertEquals("0.000", FfmpegCommandBuilder.formatSeconds(0))
        assertEquals("0.001", FfmpegCommandBuilder.formatSeconds(1))
        assertEquals("1.500", FfmpegCommandBuilder.formatSeconds(1_500))
        assertEquals("61.234", FfmpegCommandBuilder.formatSeconds(61_234))
        assertEquals("3600.000", FfmpegCommandBuilder.formatSeconds(3_600_000))
    }

    @Test
    fun emptySegmentsThrowsAsPrecondition() {
        // 阶段6：构造层明确守卫，空片段抛 IllegalArgumentException（不再是
        // first() 的 NoSuchElementException）；入口 convertWithPipe 仍先拦截
        val e = assertThrows(IllegalArgumentException::class.java) {
            FfmpegCommandBuilder.buildFrameExtractCommandArray(
                ffmpeg, input, emptyList(), AppConfig.FFmpegConfig(), outputWidth = 480
            )
        }
        assertEquals("片段列表不能为空", e.message)
    }

    @Test
    fun invalidSegmentRangeThrowsAsPrecondition() {
        // 阶段6 新增：end<=start 的片段同样在构造层明确拒绝
        assertThrows(IllegalArgumentException::class.java) {
            FfmpegCommandBuilder.buildFrameExtractCommandArray(
                ffmpeg, input, listOf(TimeRange(5_000, 5_000)),
                AppConfig.FFmpegConfig(), outputWidth = 480
            )
        }
    }

    // ---- FFmpeg 多片段 ----

    @Test
    fun multiSegmentMultiInputExactCommand() {
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input,
            listOf(TimeRange(10_000, 15_000), TimeRange(20_000, 23_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480
        )
        // 阶段2 多输入：每片段独立 -ss/-t 输入，空隙零解码，不再 trim
        val expectedGraph =
            "[0:V]setpts=PTS-STARTPTS,fps=15:round=near[v0];" +
                "[1:V]setpts=PTS-STARTPTS,fps=15:round=near[v1];" +
                "[v0][v1]concat=n=2:v=1:a=0[cat];" +
                "[cat]zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input," +
                "setsar=1:1,gradfun=1.20:10[vout]"
        assertEquals(
            listOf(
                ffmpeg, "-nostdin", "-y",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-ss", "10.000", "-t", "5.000", "-threads", "2", "-i", input,
                "-ss", "20.000", "-t", "3.000", "-threads", "2", "-i", input,
                "-filter_complex", expectedGraph,
                "-map", "[vout]",
                "-an", "-threads", "4", "-f", "yuv4mpegpipe", "-"
            ),
            command
        )
    }

    @Test
    fun multiSegmentThreeSegmentsMultiInputConcat() {
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input,
            listOf(
                TimeRange(5_000, 7_000),
                TimeRange(9_000, 10_000),
                TimeRange(30_000, 34_500)
            ),
            AppConfig.FFmpegConfig(fps = 10), outputWidth = 320
        )
        // 三组独立输入，各自 -ss/-t 只覆盖保留片段
        assertEquals(3, command.count { it == "-i" })
        val seekArgs = command.indices.filter { command[it] == "-ss" }
            .map { command[it + 1] to command[it + 3] }
        assertEquals(
            listOf("5.000" to "2.000", "9.000" to "1.000", "30.000" to "4.500"),
            seekArgs
        )
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("[0:V]setpts=PTS-STARTPTS,fps=10:round=near[v0];"))
        assertTrue(graph.contains("[1:V]setpts=PTS-STARTPTS,fps=10:round=near[v1];"))
        assertTrue(graph.contains("[2:V]setpts=PTS-STARTPTS,fps=10:round=near[v2];"))
        assertFalse(graph.contains("trim="))
        assertTrue(graph.contains("[v0][v1][v2]concat=n=3:v=1:a=0[cat];"))
        // concat 后尾部滤镜不再重复 fps（每片段已抽帧）
        val tail = graph.substringAfter("[cat]")
        assertFalse(tail.contains("fps="))
        assertTrue(tail.contains("zscale=w=320:"))
    }

    // ---- 文字 overlay ----

    @Test
    fun textOverlaySingleSegmentExactCommand() {
        val text = TextOverlayConfig(text = "你好", posX = 0.5f, posY = 0.92f)
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 4_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480,
            textOverlay = text, textPngPath = "/data/cache/text.png"
        )
        val expectedGraph = "[0:V]${defaultBaseGraph()}[base];" +
            "[base][1:v]overlay=x='(main_w-overlay_w)*0.5000'" +
            ":y='(main_h-overlay_h)*0.9200':eof_action=repeat[vout]"
        assertEquals(
            listOf(
                ffmpeg, "-nostdin", "-y",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-ss", "0.000", "-t", "4.000",
                "-threads", "4", "-i", input, "-i", "/data/cache/text.png",
                "-filter_complex", expectedGraph,
                "-map", "[vout]",
                "-an", "-threads", "4", "-f", "yuv4mpegpipe", "-"
            ),
            command
        )
    }

    @Test
    fun textOverlayMultiSegmentAfterConcat() {
        val text = TextOverlayConfig(text = "标题", posX = 0f, posY = 0f)
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input,
            listOf(TimeRange(0, 3_000), TimeRange(8_000, 11_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480,
            textOverlay = text, textPngPath = "/data/cache/text.png"
        )
        // 两片段输入之后是文字 PNG 输入（序号 2），overlay 引用 [2:v]
        assertEquals(3, command.count { it == "-i" })
        assertEquals("/data/cache/text.png", command[command.lastIndexOf("-i") + 1])
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("concat=n=2:v=1:a=0[cat];"))
        assertTrue(
            graph.endsWith(
                "[base];[base][2:v]overlay=x='(main_w-overlay_w)*0.0000'" +
                    ":y='(main_h-overlay_h)*0.0000':eof_action=repeat[vout]"
            )
        )
    }

    @Test
    fun textOverlayDownsampledPngUpscaledBeforeOverlay() {
        val text = TextOverlayConfig(text = "大字长文")
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 4_000)),
            AppConfig.FFmpegConfig(), outputWidth = 4096,
            textOverlay = text, textPngPath = "/data/cache/text.png",
            textOverlayUpscale = 2.5f
        )
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(
            graph.contains(
                "[1:v]scale=iw*2.5000:ih*2.5000:flags=lanczos[txt];[base][txt]overlay="
            )
        )
    }

    @Test
    fun textOverlayUpscaleAtOrBelowThresholdSkipsScale() {
        val text = TextOverlayConfig(text = "字")
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 4_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480,
            textOverlay = text, textPngPath = "/data/cache/text.png",
            textOverlayUpscale = 1.001f
        )
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertFalse(graph.contains("[txt]"))
        assertTrue(graph.contains("[base][1:v]overlay="))
    }

    @Test
    fun textOverlayWithoutPngPathFallsBackToPlainGraph() {
        val text = TextOverlayConfig(text = "字")
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 4_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480,
            textOverlay = text, textPngPath = null
        )
        assertFalse(command.contains("-vf"))
        assertTrue(command.contains("-filter_complex"))
        assertFalse(
            command[command.indexOf("-filter_complex") + 1].contains("overlay")
        )
        assertEquals(1, command.count { it == "-i" })
    }

    // ---- 滤镜链 ----

    @Test
    fun baseFiltersDefaultExactList() {
        assertEquals(
            listOf(
                "fps=15:round=near",
                "zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input",
                "setsar=1:1",
                "gradfun=1.20:10"
            ),
            FfmpegCommandBuilder.buildBaseFilters(AppConfig.FFmpegConfig(), 480)
        )
    }

    @Test
    fun baseFiltersAllFiltersEnabledExactListWithClamps() {
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                denoiseEnabled = true,
                denoise = AppConfig.FFmpegConfig.DenoiseConfig(),
                sharpenEnabled = true,
                sharpen = AppConfig.FFmpegConfig.SharpenConfig(),
                // threshold/range/grain 超上限，构造层钳制到 ffmpeg 合法范围
                debandEnabled = true,
                deband = AppConfig.FFmpegConfig.DebandConfig(
                    threshold = 0.8f, range = 100, grain = 200
                ),
                colorAdjustEnabled = true,
                colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                    hue = 30f, gain = 1.2f
                ),
                gradfun = true, gradfunStrength = 2.5f, gradfunRadius = 16
            )
        )
        assertEquals(
            listOf(
                "fps=15:round=near",
                "zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input",
                "setsar=1:1",
                // 降噪在调色前：先去噪再增强，不放大噪声
                "hqdn3d=2.0:1.5:3.0:2.5",
                "eq=brightness=0.02:contrast=1.08:saturation=1.1:gamma=1.02",
                "hue=h=30.0",
                "colorchannelmixer=rr=1.2:gg=1.2:bb=1.2",
                "unsharp=5:5:0.5:3:3:0.2",
                "deband=1thr=0.5000:2thr=0.5000:3thr=0.5000:4thr=0.5000:range=64:grain=100",
                "gradfun=2.50:16"
            ),
            FfmpegCommandBuilder.buildBaseFilters(config, 480)
        )
    }

    @Test
    fun baseFiltersDenoiseDistinctValuesAndZeroMapping() {
        // 四参位置映射互异值钉住（空间/时域不串位）；
        // 0 映射 0.01，避开 hqdn3d 把 0 当默认推导
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                denoiseEnabled = true,
                denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                    lumaSpatial = 4f, chromaSpatial = 3f,
                    lumaTemporal = 6f, chromaTemporal = 0f
                ),
                gradfun = false
            )
        )
        assertTrue(
            FfmpegCommandBuilder.buildBaseFilters(config, 480)
                .contains("hqdn3d=4.0:3.0:6.0:0.01")
        )
        // 关闭态保留参数不进滤镜链
        val disabled = config.copy(
            filters = config.filters.copy(denoiseEnabled = false)
        )
        assertFalse(
            FfmpegCommandBuilder.buildBaseFilters(disabled, 480)
                .any { it.startsWith("hqdn3d") }
        )
    }

    @Test
    fun baseFiltersColorAdjustWithoutHueAndGainOmitsThoseFilters() {
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                colorAdjustEnabled = true,
                colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(),
                gradfun = false
            )
        )
        val filters = FfmpegCommandBuilder.buildBaseFilters(config, 480)
        assertEquals(
            listOf(
                "fps=15:round=near",
                "zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input",
                "setsar=1:1",
                "eq=brightness=0.02:contrast=1.08:saturation=1.1:gamma=1.02"
            ),
            filters
        )
    }

    @Test
    fun baseFiltersGradfunOffAndNoFiltersIsMinimalChain() {
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(gradfun = false)
        )
        assertEquals(3, FfmpegCommandBuilder.buildBaseFilters(config, 480).size)
    }

    @Test
    fun aspectRatioCropFiltersExactStrings() {
        val expected = mapOf(
            AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9 to
                "crop=w=max(2\\,min(iw\\,ih*16/9)):h=max(2\\,min(ih\\,iw*9/16))",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 to
                "crop=w=max(2\\,min(iw\\,ih*4/3)):h=max(2\\,min(ih\\,iw*3/4))",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 to
                "crop=w=max(2\\,min(iw\\,ih)):h=max(2\\,min(iw\\,ih))",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 to
                "crop=w=max(2\\,min(iw\\,ih*9/16)):h=max(2\\,min(ih\\,iw*16/9))",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 to
                "crop=w=max(2\\,min(iw\\,ih*3/4)):h=max(2\\,min(ih\\,iw*4/3))",
            AppConfig.FFmpegConfig.AspectRatio.AUTO to ""
        )
        for ((ratio, filter) in expected) {
            assertEquals(ratio.name, filter, FfmpegCommandBuilder.buildCropFilter(ratio))
        }
        // AUTO 时基础链不含 crop；非 AUTO 时 crop 在 fps 之前
        val auto = FfmpegCommandBuilder.buildBaseFilters(AppConfig.FFmpegConfig(), 480)
        assertFalse(auto.any { it.startsWith("crop=") })
        val cropped = FfmpegCommandBuilder.buildBaseFilters(
            AppConfig.FFmpegConfig(
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1
            ), 480
        )
        assertEquals("crop=w=max(2\\,min(iw\\,ih)):h=max(2\\,min(iw\\,ih))", cropped[0])
        assertEquals("fps=15:round=near", cropped[1])
    }

    @Test
    fun userCropFilterExactStringAndPrecedenceOverAspectRatio() {
        val config = AppConfig.FFmpegConfig(
            aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9,
            cropLeft = 0.1f, cropTop = 0.2f, cropRight = 0.9f, cropBottom = 0.8f
        )
        val expected = "crop=w=max(2\\,floor(iw*0.800000/2)*2):h=max(2\\,floor(ih*0.600000/2)*2):" +
            "x=min(floor(iw*0.100000)\\,max(0\\,iw-2)):y=min(floor(ih*0.200000)\\,max(0\\,ih-2))"
        assertEquals(expected, FfmpegCommandBuilder.buildUserCropFilter(config))
        // 用户裁剪框优先，宽高比裁剪不再叠加
        val filters = FfmpegCommandBuilder.buildBaseFilters(config, 480)
        assertEquals(expected, filters[0])
        assertEquals(1, filters.count { it.startsWith("crop=") })
    }

    @Test
    fun userCropFullFrameOrInvertedProducesNoCrop() {
        // 全幅裁剪框等价于不裁
        assertEquals(
            "",
            FfmpegCommandBuilder.buildUserCropFilter(AppConfig.FFmpegConfig())
        )
        // 顺序颠倒（入口校验本应拦截）构造层防御性返回空，不拼非法滤镜
        assertEquals(
            "",
            FfmpegCommandBuilder.buildUserCropFilter(
                AppConfig.FFmpegConfig(cropLeft = 0.8f, cropRight = 0.2f)
            )
        )
        // 超出 0..1 先钳制再判定：钳后仍是全幅
        assertEquals(
            "",
            FfmpegCommandBuilder.buildUserCropFilter(
                AppConfig.FFmpegConfig(
                    cropLeft = -0.5f, cropTop = -1f, cropRight = 1.5f, cropBottom = 2f
                )
            )
        )
    }

    @Test
    fun scaleAlgorithmsAll15ProduceExactFilterStrings() {
        val expected = listOf(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36 to
                "zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE64 to
                "zscale=w=480:h=-2:filter=spline64:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_LANCZOS to
                "zscale=w=480:h=-2:filter=lanczos:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE16 to
                "zscale=w=480:h=-2:filter=spline16:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BICUBIC to
                "zscale=w=480:h=-2:filter=bicubic:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR to
                "zscale=w=480:h=-2:filter=bilinear:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_POINT to
                "zscale=w=480:h=-2:filter=point:dither=none:rangein=input:range=input",
            AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS to
                "scale=w=480:h=-2:flags=lanczos",
            AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE to
                "scale=w=480:h=-2:flags=spline",
            AppConfig.FFmpegConfig.ScaleAlgorithm.BICUBIC to
                "scale=w=480:h=-2:flags=bicubic",
            AppConfig.FFmpegConfig.ScaleAlgorithm.GAUSS to
                "scale=w=480:h=-2:flags=gauss",
            AppConfig.FFmpegConfig.ScaleAlgorithm.SINC to
                "scale=w=480:h=-2:flags=sinc",
            AppConfig.FFmpegConfig.ScaleAlgorithm.BILINEAR to
                "scale=w=480:h=-2:flags=bilinear",
            AppConfig.FFmpegConfig.ScaleAlgorithm.AREA to
                "scale=w=480:h=-2:flags=area",
            AppConfig.FFmpegConfig.ScaleAlgorithm.NEAREST to
                "scale=w=480:h=-2:flags=neighbor"
        )
        assertEquals(15, expected.size)
        for ((algorithm, filter) in expected) {
            assertEquals(
                algorithm.name, filter,
                FfmpegCommandBuilder.buildScaleFilter(
                    AppConfig.FFmpegConfig(scaleAlgorithm = algorithm), 480
                )
            )
        }
    }

    @Test
    fun zscaleDitherAll4ModesAndSwscaleIgnoresDither() {
        val expected = listOf(
            AppConfig.FFmpegConfig.ZscaleDither.NONE to "dither=none",
            AppConfig.FFmpegConfig.ZscaleDither.ORDERED to "dither=ordered",
            AppConfig.FFmpegConfig.ZscaleDither.RANDOM to "dither=random",
            AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION to "dither=error_diffusion"
        )
        for ((dither, part) in expected) {
            val filter = FfmpegCommandBuilder.buildScaleFilter(
                AppConfig.FFmpegConfig(zscaleDither = dither), 480
            )
            assertTrue(dither.name, filter.contains(":$part:"))
        }
        // swscale 档抖动设置不生效，串里不出现 dither
        val swscale = FfmpegCommandBuilder.buildScaleFilter(
            AppConfig.FFmpegConfig(
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION
            ), 480
        )
        assertEquals("scale=w=480:h=-2:flags=lanczos", swscale)
    }

    // ---- 四预设（绑定 SettingsParams.applyTo，改表即测漂移） ----

    private fun presetCommands(
        presetKey: String,
        outputWidth: Int,
        resolvedFps: Int? = null
    ): Pair<List<String>, List<String>> {
        val preset = SettingsParams.presets.first { it.key == presetKey }
        val applied = preset.applyTo(AppConfig())
        val ffmpegConfig = if (resolvedFps != null) {
            applied.ffmpeg.copy(fps = resolvedFps)
        } else {
            applied.ffmpeg
        }
        val ffmpegCommand = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 5_000)), ffmpegConfig, outputWidth
        )
        val gifskiCommand = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif", applied.gifski, ffmpegConfig, outputWidth
        )
        return ffmpegCommand to gifskiCommand
    }

    @Test
    fun presetSmallVolumeCommands() {
        val (ffmpegCommand, gifskiCommand) = presetCommands("small", 240)
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-filter_complex") + 1]
        assertTrue(vf.startsWith("[0:V]fps=10:round=near,"))
        assertTrue(vf.contains("zscale=w=240:h=-2:filter=bilinear:dither=none:"))
        assertEquals(
            listOf(
                gifski, "--quality", "70", "--motion-quality", "70",
                "--repeat", "0", "--fps", "10", "--width", "240",
                "--fast", "--lossy-quality", "70",
                "--output", "/data/cache/out.gif", "-"
            ),
            gifskiCommand
        )
    }

    @Test
    fun presetStandardCommands() {
        // 标准档缩放 spline36 与默认配置对齐（新装即高亮标准）
        val (ffmpegCommand, gifskiCommand) = presetCommands("standard", 480)
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-filter_complex") + 1]
        assertTrue(vf.contains("zscale=w=480:h=-2:filter=spline36:dither=none:"))
        assertEquals(
            listOf(
                gifski, "--quality", "90", "--motion-quality", "100",
                "--repeat", "0", "--fps", "15", "--width", "480",
                "--output", "/data/cache/out.gif", "-"
            ),
            gifskiCommand
        )
    }

    @Test
    fun presetHighQualityCommands() {
        val (ffmpegCommand, gifskiCommand) = presetCommands("high", 720)
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-filter_complex") + 1]
        assertTrue(vf.startsWith("[0:V]fps=24:round=near,"))
        assertTrue(vf.contains("zscale=w=720:h=-2:filter=spline36:dither=ordered:"))
        assertEquals("24", gifskiCommand[gifskiCommand.indexOf("--fps") + 1])
        assertEquals("720", gifskiCommand[gifskiCommand.indexOf("--width") + 1])
        assertFalse(gifskiCommand.contains("--lossy-quality"))
        assertFalse(gifskiCommand.contains("--fast"))
    }

    @Test
    fun presetUltimateCommandsWithResolvedAutoFps() {
        // 极致预设 fps=15 只是占位，convertWithPipe 入口按源整除解析后
        // 才传给构造层；这里以源 48fps 解析出 24 的生效配置钉快照
        assertEquals(24, AppConfig.divisorFps(48f))
        val (ffmpegCommand, gifskiCommand) =
            presetCommands("ultimate", 640, resolvedFps = 24)
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-filter_complex") + 1]
        assertEquals(
            "[0:V]fps=24:round=near," +
                "zscale=w=640:h=-2:filter=spline36:dither=error_diffusion" +
                ":rangein=input:range=input,setsar=1:1,gradfun=1.20:10[vout]",
            vf
        )
        assertEquals(
            listOf(
                gifski, "--quality", "100", "--motion-quality", "100",
                "--repeat", "0", "--fps", "24", "--width", "640",
                "--output", "/data/cache/out.gif", "-"
            ),
            gifskiCommand
        )
    }

    @Test
    fun sharpenDistinctXyPositionMapping() {
        // X/Y 互异值钉位置：lumaX:lumaY:lumaAmt:chromaX:chromaY:chromaAmt
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                sharpenEnabled = true,
                sharpen = AppConfig.FFmpegConfig.SharpenConfig(
                    lumaSizeX = 3, lumaSizeY = 7, lumaAmount = 1.1f,
                    chromaSizeX = 9, chromaSizeY = 5, chromaAmount = 0.3f
                ),
                gradfun = false
            )
        )
        assertTrue(
            FfmpegCommandBuilder.buildBaseFilters(config, 480)
                .contains("unsharp=3:7:1.1:9:5:0.3")
        )
    }

    @Test
    fun debandNormalRangeExactSnapshot() {
        // 正常区间精确快照（不只测超范围钳制）
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
                debandEnabled = true,
                deband = AppConfig.FFmpegConfig.DebandConfig(
                    threshold = 0.25f, range = 12, grain = 30
                ),
                gradfun = false
            )
        )
        assertTrue(
            FfmpegCommandBuilder.buildBaseFilters(config, 480).contains(
                "deband=1thr=0.2500:2thr=0.2500:3thr=0.2500:" +
                    "4thr=0.2500:range=12:grain=30"
            )
        )
    }

    @Test
    fun cappedFpsThreadsAndOriginalWidthReachCommandLayer() {
        // 手动帧率封顶/线程封顶解析后进命令；原分辨率生效宽进缩放
        val cappedFps = ConversionBudget.cappedFps(30, 15f)
        val threads = ConversionBudget.effectiveThreads(8, cores = 4)
        assertEquals(15, cappedFps)
        assertEquals(3, threads)
        val resolution = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(useOriginalResolution = true, resolution = 480),
            sourceWidth = 1080, sourceHeight = 2400
        )
        assertEquals(1080, resolution.effectiveWidth)
        val config = AppConfig.FFmpegConfig(
            fps = cappedFps, threads = threads, useOriginalResolution = true
        )
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 5_000)), config,
            outputWidth = resolution.effectiveWidth
        )
        assertEquals("3", command[command.indexOf("-filter_threads") + 1])
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.startsWith("[0:V]fps=15:round=near,"))
        assertTrue(graph.contains("zscale=w=1080:"))
    }

    // ---- Gifski 命令 ----

    @Test
    fun gifskiDefaultExactCommand() {
        assertEquals(
            listOf(
                gifski, "--quality", "90", "--motion-quality", "100",
                "--repeat", "0", "--fps", "15", "--width", "480",
                "--output", "/data/cache/out.gif", "-"
            ),
            FfmpegCommandBuilder.buildGifskiCommandArray(
                gifski, "/data/cache/out.gif",
                AppConfig.GifskiConfig(), AppConfig.FFmpegConfig(), 480
            )
        )
    }

    @Test
    fun gifskiFastLossyAndRepeatOrder() {
        val command = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(
                quality = 80, motionQuality = 60, repeat = 3,
                fastMode = true, lossyQuality = 50
            ),
            AppConfig.FFmpegConfig(), 480
        )
        assertEquals(
            listOf(
                gifski, "--quality", "80", "--motion-quality", "60",
                "--repeat", "3", "--fps", "15", "--width", "480",
                "--fast", "--lossy-quality", "50",
                "--output", "/data/cache/out.gif", "-"
            ),
            command
        )
    }

    @Test
    fun gifskiSpeedScalesOutputFpsWithTwoDecimals() {
        val command = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(speed = 1.5f),
            AppConfig.FFmpegConfig(fps = 15), 480
        )
        assertEquals("22.50", command[command.indexOf("--fps") + 1])
        // 整数结果不带小数
        val integral = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(speed = 2f),
            AppConfig.FFmpegConfig(fps = 15), 480
        )
        assertEquals("30", integral[integral.indexOf("--fps") + 1])
    }

    @Test
    fun gifskiFpsClampedToGifLimits() {
        // 入口校验本应拦截 fps×speed>50，构造层仍钳到 50 兜底（特征测试）
        val tooFast = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(speed = 3f),
            AppConfig.FFmpegConfig(fps = 24), 480
        )
        assertEquals("50", tooFast[tooFast.indexOf("--fps") + 1])
        val tooSlow = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(speed = 0.1f),
            AppConfig.FFmpegConfig(fps = 1), 480
        )
        assertEquals("0.50", tooSlow[tooSlow.indexOf("--fps") + 1])
    }

    @Test
    fun gifskiWidthMatchesFfmpegEffectiveWidth() {
        // 两边共用生效宽度，绕开 gifski 默认 800 上限且不静默截断
        val command = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif",
            AppConfig.GifskiConfig(), AppConfig.FFmpegConfig(), 4096
        )
        assertEquals("4096", command[command.indexOf("--width") + 1])
    }

    // ---- 阶段2 新增：多输入回退/帧数口径/zscale 回退映射 ----

    @Test
    fun manySegmentsBeyondLimitFallBackToTrimConcat() {
        val segments = (0 until 17).map { i ->
            TimeRange(i * 10_000L, i * 10_000L + 2_000L)
        }
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, segments, AppConfig.FFmpegConfig(), outputWidth = 480
        )
        // 超上限回退单输入 trim/concat 保底通路
        assertEquals(1, command.count { it == "-i" })
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("[0:V]trim=start=0.000:end=2.000"))
        assertTrue(graph.contains("concat=n=17:v=1:a=0"))
    }

    @Test
    fun expectedFrameCountSumsPerSegmentRounding() {
        // 每片段 700ms@15fps=10.5→11 帧，三片段 33；总时长一次取整为 32
        val windows = listOf(
            TimeRange(0, 700), TimeRange(5_000, 5_700), TimeRange(9_000, 9_700)
        )
        assertEquals(33L, FfmpegCommandBuilder.expectedFrameCount(windows, 15))
        assertEquals(75L, FfmpegCommandBuilder.expectedFrameCount(
            listOf(TimeRange(0, 5_000)), 15))
        assertEquals(1L, FfmpegCommandBuilder.expectedFrameCount(
            listOf(TimeRange(0, 10)), 15))
        assertEquals(0L, FfmpegCommandBuilder.expectedFrameCount(windows, 0))
    }

    @Test
    fun fallbackScaleAlgorithmMapsEveryZscaleTier() {
        val map = AppConfig.FFmpegConfig.ScaleAlgorithm.entries
            .associateWith { FfmpegCommandBuilder.fallbackScaleAlgorithm(it) }
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE64])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_LANCZOS])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.SPLINE,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE16])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.BICUBIC,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BICUBIC])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.BILINEAR,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR])
        assertEquals(AppConfig.FFmpegConfig.ScaleAlgorithm.NEAREST,
            map[AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_POINT])
        // swscale 档无需回退
        assertEquals(null, map[AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS])
        assertEquals(null, map[AppConfig.FFmpegConfig.ScaleAlgorithm.NEAREST])
    }

    @Test
    fun sixteenSegmentsStillUseMultiInput() {
        val segments = (0 until 16).map { i ->
            TimeRange(i * 10_000L, i * 10_000L + 2_000L)
        }
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, segments, AppConfig.FFmpegConfig(), outputWidth = 480
        )
        assertEquals(16, command.count { it == "-i" })
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("[15:V]setpts=PTS-STARTPTS"))
        assertFalse(graph.contains("trim="))
    }

    @Test
    fun userCropXYClampedToFrameMinus2() {
        // 极小裁剪框贴右下边：x/y 表达式必须钳到 iw-2/ih-2（G2b）
        val filter = FfmpegCommandBuilder.buildUserCropFilter(
            AppConfig.FFmpegConfig(
                cropLeft = 0.999f, cropTop = 0.999f,
                cropRight = 1f, cropBottom = 1f
            )
        )
        assertTrue(filter.contains("x=min(floor(iw*0.999000)\\,max(0\\,iw-2))"))
        assertTrue(filter.contains("y=min(floor(ih*0.999000)\\,max(0\\,ih-2))"))
    }

}
