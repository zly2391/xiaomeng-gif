package com.example.gifconverter.processor

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 命令构造快照测试（重构阶段1 安全网）：逐字钉住 FFmpeg/Gifski 命令数组，
 * 阶段2 拆层/切多输入时以此证明「改前=改后」（预期变更须逐条改快照并注明）。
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
                "-ss", "1.000", "-t", "5.000",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-i", input,
                "-an", "-vf", defaultBaseGraph(),
                "-threads", "4", "-f", "yuv4mpegpipe", "-"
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
        assertTrue(command[command.indexOf("-vf") + 1].startsWith("fps=24:round=near,"))
        assertTrue(command[command.indexOf("-vf") + 1].contains("zscale=w=640:"))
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
        // 特征测试：入口 convertWithPipe 已拦截空片段，构造层以 first() 抛错为前提
        assertThrows(NoSuchElementException::class.java) {
            FfmpegCommandBuilder.buildFrameExtractCommandArray(
                ffmpeg, input, emptyList(), AppConfig.FFmpegConfig(), outputWidth = 480
            )
        }
    }

    // ---- FFmpeg 多片段 ----

    @Test
    fun multiSegmentTrimConcatExactCommand() {
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input,
            listOf(TimeRange(10_000, 15_000), TimeRange(20_000, 23_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480
        )
        val expectedGraph =
            "[0:v]trim=start=0.000:end=5.000,setpts=PTS-STARTPTS,fps=15:round=near[v0];" +
                "[0:v]trim=start=10.000:end=13.000,setpts=PTS-STARTPTS,fps=15:round=near[v1];" +
                "[v0][v1]concat=n=2:v=1:a=0[cat];" +
                "[cat]zscale=w=480:h=-2:filter=spline36:dither=none:rangein=input:range=input," +
                "setsar=1:1,gradfun=1.20:10[vout]"
        assertEquals(
            listOf(
                ffmpeg, "-nostdin", "-y",
                "-ss", "10.000", "-t", "13.000",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-i", input,
                "-an", "-filter_complex", expectedGraph,
                "-map", "[vout]",
                "-threads", "4", "-f", "yuv4mpegpipe", "-"
            ),
            command
        )
    }

    @Test
    fun multiSegmentThreeSegmentsConcatCountAndRelativeTimes() {
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input,
            listOf(
                TimeRange(5_000, 7_000),
                TimeRange(9_000, 10_000),
                TimeRange(30_000, 34_500)
            ),
            AppConfig.FFmpegConfig(fps = 10), outputWidth = 320
        )
        // 输入从最早片段起读、时长覆盖到最晚片段（空隙也解码，阶段2 多输入要改的正是这里）
        assertEquals("5.000", command[command.indexOf("-ss") + 1])
        assertEquals("29.500", command[command.indexOf("-t") + 1])
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("trim=start=0.000:end=2.000,setpts=PTS-STARTPTS,fps=10:round=near[v0];"))
        assertTrue(graph.contains("trim=start=4.000:end=5.000,setpts=PTS-STARTPTS,fps=10:round=near[v1];"))
        assertTrue(graph.contains("trim=start=25.000:end=29.500,setpts=PTS-STARTPTS,fps=10:round=near[v2];"))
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
        val expectedGraph = "[0:v]${defaultBaseGraph()}[base];" +
            "[base][1:v]overlay=x='(main_w-overlay_w)*0.5000'" +
            ":y='(main_h-overlay_h)*0.9200':eof_action=repeat[vout]"
        assertEquals(
            listOf(
                ffmpeg, "-nostdin", "-y",
                "-ss", "0.000", "-t", "4.000",
                "-progress", "pipe:2", "-nostats",
                "-filter_threads", "4", "-filter_complex_threads", "4",
                "-i", input, "-i", "/data/cache/text.png",
                "-an", "-filter_complex", expectedGraph,
                "-map", "[vout]",
                "-threads", "4", "-f", "yuv4mpegpipe", "-"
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
        // 第二输入在主输入之后、-an 之前
        assertEquals(
            listOf("-i", input, "-i", "/data/cache/text.png", "-an"),
            command.subList(command.indexOf("-i"), command.indexOf("-an") + 1)
        )
        val graph = command[command.indexOf("-filter_complex") + 1]
        assertTrue(graph.contains("concat=n=2:v=1:a=0[cat];"))
        assertTrue(
            graph.endsWith(
                "[base];[base][1:v]overlay=x='(main_w-overlay_w)*0.0000'" +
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
    fun textOverlayWithoutPngPathFallsBackToPlainVf() {
        val text = TextOverlayConfig(text = "字")
        val command = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 4_000)),
            AppConfig.FFmpegConfig(), outputWidth = 480,
            textOverlay = text, textPngPath = null
        )
        assertTrue(command.contains("-vf"))
        assertFalse(command.contains("-filter_complex"))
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
                denoise = AppConfig.FFmpegConfig.DenoiseConfig(),
                sharpen = AppConfig.FFmpegConfig.SharpenConfig(),
                // threshold/range/grain 超上限，构造层钳制到 ffmpeg 合法范围
                deband = AppConfig.FFmpegConfig.DebandConfig(
                    threshold = 0.8f, range = 100, grain = 200
                ),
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
                "eq=brightness=0.02:contrast=1.08:saturation=1.1:gamma=1.02",
                "hue=h=30.0",
                "colorchannelmixer=rr=1.2:gg=1.2:bb=1.2",
                "hqdn3d=0.1:0.1:0.1:0.1",
                "unsharp=5:5:0.5:3:3:0.2",
                "deband=1thr=0.5000:2thr=0.5000:3thr=0.5000:4thr=0.5000:range=64:grain=100",
                "gradfun=2.50:16"
            ),
            FfmpegCommandBuilder.buildBaseFilters(config, 480)
        )
    }

    @Test
    fun baseFiltersColorAdjustWithoutHueAndGainOmitsThoseFilters() {
        val config = AppConfig.FFmpegConfig(
            filters = AppConfig.FFmpegConfig.FilterConfig(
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
                "crop=w=min(iw\\,ih*16/9):h=min(ih\\,iw*9/16)",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_4_3 to
                "crop=w=min(iw\\,ih*4/3):h=min(ih\\,iw*3/4)",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1 to
                "crop=w=min(iw\\,ih):h=min(iw\\,ih)",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16 to
                "crop=w=min(iw\\,ih*9/16):h=min(ih\\,iw*16/9)",
            AppConfig.FFmpegConfig.AspectRatio.RATIO_3_4 to
                "crop=w=min(iw\\,ih*3/4):h=min(ih\\,iw*4/3)",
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
        assertEquals("crop=w=min(iw\\,ih):h=min(iw\\,ih)", cropped[0])
        assertEquals("fps=15:round=near", cropped[1])
    }

    @Test
    fun userCropFilterExactStringAndPrecedenceOverAspectRatio() {
        val config = AppConfig.FFmpegConfig(
            aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_16_9,
            cropLeft = 0.1f, cropTop = 0.2f, cropRight = 0.9f, cropBottom = 0.8f
        )
        val expected = "crop=w=floor(iw*0.800000/2)*2:h=floor(ih*0.600000/2)*2:" +
            "x=floor(iw*0.100000):y=floor(ih*0.200000)"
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

    // ---- 四预设（数值与 SettingsActivity.applyPreset 调用一致） ----

    private fun presetCommands(
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        outputWidth: Int
    ): Pair<List<String>, List<String>> {
        val ffmpegCommand = FfmpegCommandBuilder.buildFrameExtractCommandArray(
            ffmpeg, input, listOf(TimeRange(0, 5_000)), ffmpegConfig, outputWidth
        )
        val gifskiCommand = FfmpegCommandBuilder.buildGifskiCommandArray(
            gifski, "/data/cache/out.gif", gifskiConfig, ffmpegConfig, outputWidth
        )
        return ffmpegCommand to gifskiCommand
    }

    @Test
    fun presetSmallVolumeCommands() {
        val (ffmpegCommand, gifskiCommand) = presetCommands(
            AppConfig.FFmpegConfig(
                fps = 10, resolution = 240,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
            ),
            AppConfig.GifskiConfig(
                quality = 70, motionQuality = 70, lossyQuality = 70, fastMode = true
            ),
            outputWidth = 240
        )
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-vf") + 1]
        assertTrue(vf.startsWith("fps=10:round=near,"))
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
        val (ffmpegCommand, gifskiCommand) = presetCommands(
            AppConfig.FFmpegConfig(
                fps = 15, resolution = 480,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE16,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.NONE
            ),
            AppConfig.GifskiConfig(quality = 90, motionQuality = 100, lossyQuality = 100),
            outputWidth = 480
        )
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-vf") + 1]
        assertTrue(vf.contains("zscale=w=480:h=-2:filter=spline16:dither=none:"))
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
        val (ffmpegCommand, gifskiCommand) = presetCommands(
            AppConfig.FFmpegConfig(
                fps = 24, resolution = 720,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ORDERED
            ),
            AppConfig.GifskiConfig(quality = 100, motionQuality = 100, lossyQuality = 100),
            outputWidth = 720
        )
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-vf") + 1]
        assertTrue(vf.startsWith("fps=24:round=near,"))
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
        val resolved = AppConfig.FFmpegConfig(
            fps = AppConfig.divisorFps(48f), resolution = 640,
            scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
            autoFpsFromSource = true
        )
        assertEquals(24, resolved.fps)
        val (ffmpegCommand, gifskiCommand) = presetCommands(
            resolved,
            AppConfig.GifskiConfig(quality = 100, motionQuality = 100, lossyQuality = 100),
            outputWidth = 640
        )
        val vf = ffmpegCommand[ffmpegCommand.indexOf("-vf") + 1]
        assertEquals(
            "fps=24:round=near," +
                "zscale=w=640:h=-2:filter=spline36:dither=error_diffusion" +
                ":rangein=input:range=input,setsar=1:1,gradfun=1.20:10",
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
}
