package com.example.gifconverter.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfigTest {

    private fun config(
        ffmpeg: AppConfig.FFmpegConfig = AppConfig.FFmpegConfig(),
        gifski: AppConfig.GifskiConfig = AppConfig.GifskiConfig()
    ) = AppConfig(ffmpeg, gifski)

    @Test
    fun defaultConfigIsValid() {
        assertTrue(AppConfig().isValid())
    }

    @Test
    fun fpsOutOfRangeIsInvalid() {
        // 与滑杆一致 5-30
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 0)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 1)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 4)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 31)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 61)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(fps = 5)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(fps = 30)).isValid())
    }

    @Test
    fun resolutionOutOfRangeIsInvalid() {
        // 与滑杆一致 240-1080
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 99)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 239)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 1081)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 4097)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 240)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 1080)).isValid())
    }

    @Test
    fun gifskiQualityOutOfRangeIsInvalid() {
        // 与滑杆一致：quality/motion 50-100、repeat 0-10、lossy 0-100
        assertFalse(config(gifski = AppConfig.GifskiConfig(quality = 0)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(quality = 49)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(quality = 101)).isValid())
        assertTrue(config(gifski = AppConfig.GifskiConfig(quality = 50)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(motionQuality = 0)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(motionQuality = 49)).isValid())
        assertTrue(config(gifski = AppConfig.GifskiConfig(motionQuality = 50)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(lossyQuality = -1)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(lossyQuality = 101)).isValid())
        assertTrue(config(gifski = AppConfig.GifskiConfig(lossyQuality = 0)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(repeat = -1)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(repeat = 11)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(repeat = 65536)).isValid())
        assertTrue(config(gifski = AppConfig.GifskiConfig(repeat = 10)).isValid())
    }

    @Test
    fun nanAndInfiniteSpeedAreInvalid() {
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = Float.NaN)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = Float.POSITIVE_INFINITY)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = 0.4f)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = 3.1f)).isValid())
    }

    @Test
    fun fpsTimesSpeedValidatedByEffectiveFps() {
        val c = config(
            ffmpeg = AppConfig.FFmpegConfig(fps = 30),
            gifski = AppConfig.GifskiConfig(speed = 2f)
        )
        // 源 15fps：生效帧率封顶 15，15×2=30 合法（旧口径用未封顶
        // 30×2=60 误杀，转换与抽样双双失败）
        assertTrue(c.isValid(sourceFps = 15f))
        // 源 60fps：生效 30，30×2=60 真超限仍拒
        assertFalse(c.isValid(sourceFps = 60f))
        // 源未知（设置页保存）：合法性取决于源，不误杀，转换时复检
        assertTrue(c.isValid())
        // 25fps × 2x = 50，恰在上限内
        assertTrue(
            config(
                ffmpeg = AppConfig.FFmpegConfig(fps = 25),
                gifski = AppConfig.GifskiConfig(speed = 2f)
            ).isValid(sourceFps = 60f)
        )
        // autoFps 同口径：源 60 整除 20，20×3=60 超限；源 30 整除 15 合法
        val auto = config(
            ffmpeg = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true),
            gifski = AppConfig.GifskiConfig(speed = 3f)
        )
        assertFalse(auto.isValid(sourceFps = 60f))
        assertTrue(auto.isValid(sourceFps = 30f))
    }

    @Test
    fun effectiveFpsUnifiesCapAndDivisor() {
        val manual = AppConfig.FFmpegConfig(fps = 30)
        assertEquals(15, AppConfig.effectiveFps(manual, 15f))
        assertEquals(30, AppConfig.effectiveFps(manual, 60f))
        assertEquals(30, AppConfig.effectiveFps(manual, null))
        assertEquals(16, AppConfig.effectiveFps(manual, 15.2f))
        val auto = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true)
        assertEquals(20, AppConfig.effectiveFps(auto, 60f))
        assertEquals(15, AppConfig.effectiveFps(auto, null))
    }

    @Test
    fun cropNanInvertedOrOutOfRangeIsInvalid() {
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(cropLeft = Float.NaN)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(cropRight = Float.POSITIVE_INFINITY)).isValid())
        assertFalse(
            config(ffmpeg = AppConfig.FFmpegConfig(cropLeft = 0.8f, cropRight = 0.2f)).isValid()
        )
        assertFalse(
            config(ffmpeg = AppConfig.FFmpegConfig(cropTop = 0.9f, cropBottom = 0.1f)).isValid()
        )
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(cropLeft = -0.1f)).isValid())
        assertTrue(
            config(
                ffmpeg = AppConfig.FFmpegConfig(
                    cropLeft = 0.1f, cropTop = 0.1f, cropRight = 0.9f, cropBottom = 0.9f
                )
            ).isValid()
        )
    }

    @Test
    fun debandInvalidValuesAreRejected() {
        fun withDeband(d: AppConfig.FFmpegConfig.DebandConfig) = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(debandEnabled = true, deband = d)
            )
        )
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = Float.NaN)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = 1.1f)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 0)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 21)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 65)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 20)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(grain = -1)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(grain = 101)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig(grain = 100)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = 0f)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = 0.6f)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = 0.5f)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig()).isValid())
    }

    @Test
    fun denoiseNanIsRejected() {
        val c = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(lumaSpatial = Float.NaN)
                )
            )
        )
        assertFalse(c.isValid())
    }

    @Test
    fun sharpenEvenSizeOrNanAmountIsRejected() {
        fun withSharpen(s: AppConfig.FFmpegConfig.SharpenConfig) = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(sharpenEnabled = true, sharpen = s)
            )
        )
        assertFalse(withSharpen(AppConfig.FFmpegConfig.SharpenConfig(lumaSizeX = 4)).isValid())
        assertFalse(withSharpen(AppConfig.FFmpegConfig.SharpenConfig(lumaAmount = Float.NaN)).isValid())
        assertTrue(withSharpen(AppConfig.FFmpegConfig.SharpenConfig()).isValid())
    }

    @Test
    fun colorAdjustNanIsRejected() {
        val c = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    colorAdjustEnabled = true,
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(brightness = Float.NaN)
                )
            )
        )
        assertFalse(c.isValid())
    }

    @Test
    fun gradfunNanStrengthRejectedOnlyWhenEnabled() {
        val enabled = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = true, gradfunStrength = Float.NaN
                )
            )
        )
        assertFalse(enabled.isValid())

        val disabled = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = false, gradfunStrength = Float.NaN
                )
            )
        )
        assertTrue(disabled.isValid())
    }

    @Test
    fun threadsOutOfRangeIsInvalid() {
        // 与滑杆一致 1-8
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(threads = 0)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(threads = 9)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(threads = 33)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(threads = 1)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(threads = 8)).isValid())
    }

    @Test
    fun divisorFpsPicksEvenSubsample() {
        assertEquals(15, AppConfig.divisorFps(30f))
        assertEquals(20, AppConfig.divisorFps(60f))
        assertEquals(24, AppConfig.divisorFps(24f))
        assertEquals(24, AppConfig.divisorFps(48f))
        assertEquals(24, AppConfig.divisorFps(120f))
        assertEquals(15, AppConfig.divisorFps(29.97f))
        assertEquals(20, AppConfig.divisorFps(59.94f))
        assertEquals(24, AppConfig.divisorFps(23.976f))
    }

    @Test
    fun divisorFpsRoundsNonDivisibleSources() {
        // 25/2=12.5 四舍五入到 13；50/3≈16.7 取 17
        // 24.1 略超上限取上限，不再腰斩到 12（阶段2 不连续修复）
        assertEquals(24, AppConfig.divisorFps(24.1f))
        assertEquals(24, AppConfig.divisorFps(24.5f))
        assertEquals(13, AppConfig.divisorFps(25f))
        assertEquals(17, AppConfig.divisorFps(50f))
    }

    @Test
    fun divisorFpsFallsBackWhenUnknown() {
        assertEquals(15, AppConfig.divisorFps(null))
        assertEquals(15, AppConfig.divisorFps(0f))
        assertEquals(15, AppConfig.divisorFps(-30f))
        assertEquals(15, AppConfig.divisorFps(Float.NaN))
        assertEquals(15, AppConfig.divisorFps(Float.POSITIVE_INFINITY))
    }

    @Test
    fun divisorFpsKeepsLowSourceRates() {
        assertEquals(12, AppConfig.divisorFps(12f))
        assertEquals(1, AppConfig.divisorFps(0.5f))
    }

    @Test
    fun scaleAlgorithmsAre15InOrderWith7Zscale() {
        val all = AppConfig.FFmpegConfig.ScaleAlgorithm.values()
        assertEquals(15, all.size)
        assertEquals(
            listOf(
                "spline36", "spline64", "lanczos", "spline16", "bicubic",
                "bilinear", "point",
                "lanczos", "spline", "bicubic", "gauss", "sinc",
                "bilinear", "area", "neighbor"
            ),
            all.map { it.filterName }
        )
        assertEquals(7, all.count { it.isZscale })
        assertTrue(all.take(7).all { it.isZscale })
        assertTrue(all.drop(7).none { it.isZscale })
        // 既有枚举名不得改名（持久化按 name 存）
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            AppConfig.FFmpegConfig.ScaleAlgorithm.valueOf("ZSCALE_SPLINE36")
        )
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.NEAREST,
            AppConfig.FFmpegConfig.ScaleAlgorithm.valueOf("NEAREST")
        )
    }

    @Test
    fun zscaleDitherHas4Modes() {
        val all = AppConfig.FFmpegConfig.ZscaleDither.values()
        assertEquals(4, all.size)
        assertEquals(
            listOf("none", "ordered", "random", "error_diffusion"),
            all.map { it.filterName }
        )
    }

    @Test
    fun buildScaleFilterStringForZscaleIncludesDitherAndRangePassthrough() {
        assertEquals(
            "zscale=w=640:h=-2:filter=spline36:dither=error_diffusion" +
                ":rangein=input:range=input",
            AppConfig.buildScaleFilterString(
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
                AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
                640
            )
        )
        assertEquals(
            "zscale=w=240:h=-2:filter=bilinear:dither=none:rangein=input:range=input",
            AppConfig.buildScaleFilterString(
                AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_BILINEAR,
                AppConfig.FFmpegConfig.ZscaleDither.NONE,
                240
            )
        )
    }

    @Test
    fun buildScaleFilterStringForSwscaleKeepsFlagsAndIgnoresDither() {
        assertEquals(
            "scale=w=480:h=-2:flags=lanczos",
            AppConfig.buildScaleFilterString(
                AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS,
                AppConfig.FFmpegConfig.ZscaleDither.ERROR_DIFFUSION,
                480
            )
        )
    }

    @Test
    fun defaultScaleAlgorithmIsZscaleSpline36AndDitherNone() {
        val ffmpeg = AppConfig().ffmpeg
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            ffmpeg.scaleAlgorithm
        )
        assertEquals(AppConfig.FFmpegConfig.ZscaleDither.NONE, ffmpeg.zscaleDither)
    }

    @Test
    fun outputWidthDoesNotUpscaleSmallSource() {
        // 真机案例：源 576x768、设置 640，原先被放大到 640x854
        val r = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(resolution = 640), 576, 768
        )
        assertEquals(576, r.effectiveWidth)
        assertEquals(576, r.visibleSourceWidth)
        assertTrue(r.cappedBySource)
    }

    @Test
    fun outputWidthShrinksLargeSourceAndKeepsEqualWidth() {
        val shrink = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(resolution = 640), 1920, 1080
        )
        assertEquals(640, shrink.effectiveWidth)
        assertFalse(shrink.cappedBySource)
        val equal = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(resolution = 640), 640, 854
        )
        assertEquals(640, equal.effectiveWidth)
        assertFalse(equal.cappedBySource)
    }

    @Test
    fun outputWidthCappedByCroppedVisibleWidth() {
        // 源 1280 宽裁掉左右各 1/4，可见宽 640，设置 800 只能出 640
        val r = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(
                resolution = 800, cropLeft = 0.25f, cropRight = 0.75f
            ),
            1280, 720
        )
        assertEquals(640, r.visibleSourceWidth)
        assertEquals(640, r.effectiveWidth)
        assertTrue(r.cappedBySource)
    }

    @Test
    fun userCropTakesPrecedenceOverAspectRatioForVisibleSize() {
        // 与滤镜链一致：用户裁剪框生效时不再叠加宽高比裁剪
        val visible = AppConfig.visibleSourceSize(
            AppConfig.FFmpegConfig(
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_1_1,
                cropLeft = 0.25f, cropRight = 0.75f
            ),
            1280, 720
        )
        assertEquals(640 to 720, visible)
    }

    @Test
    fun outputWidthCappedByAspectRatioCrop() {
        // 1920x1080 裁 9:16，可见宽 floor(1080*9/16)=607，向下取偶 606
        val r = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(
                resolution = 640,
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16
            ),
            1920, 1080
        )
        assertEquals(607, r.visibleSourceWidth)
        assertEquals(606, r.effectiveWidth)
        assertTrue(r.cappedBySource)
    }

    @Test
    fun outputWidthRoundsOddDownToEven() {
        assertEquals(
            576,
            AppConfig.resolveOutputWidth(
                AppConfig.FFmpegConfig(resolution = 640), 577, 768
            ).effectiveWidth
        )
        assertEquals(
            640,
            AppConfig.resolveOutputWidth(
                AppConfig.FFmpegConfig(resolution = 641), 1920, 1080
            ).effectiveWidth
        )
    }

    @Test
    fun outputWidthFallsBackToSettingWhenSourceUnknown() {
        val r = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(resolution = 640), null, null
        )
        assertEquals(640, r.effectiveWidth)
        assertEquals(null, r.visibleSourceWidth)
        assertFalse(r.cappedBySource)
        // 非法源尺寸同样回退，不失败
        assertEquals(
            640,
            AppConfig.resolveOutputWidth(
                AppConfig.FFmpegConfig(resolution = 640), 0, -1
            ).effectiveWidth
        )
    }

    @Test
    fun originalResolutionUsesVisibleWidthAndCapsAt4096() {
        val original = AppConfig.FFmpegConfig(
            resolution = 480, useOriginalResolution = true
        )
        assertEquals(
            1280,
            AppConfig.resolveOutputWidth(original, 1280, 720).effectiveWidth
        )
        assertEquals(
            4096,
            AppConfig.resolveOutputWidth(original, 7680, 4320).effectiveWidth
        )
        // 原分辨率模式读不到源尺寸时回退设置宽度
        assertEquals(
            480,
            AppConfig.resolveOutputWidth(original, null, null).effectiveWidth
        )
    }

    @Test
    fun outputWidthMinimumIsTwoForTinyCrop() {
        val r = AppConfig.resolveOutputWidth(
            AppConfig.FFmpegConfig(resolution = 640, cropRight = 0.01f),
            100, 100
        )
        assertEquals(2, r.effectiveWidth)
    }

    // ---------- autoFps×speed 校验口径（检查报告先修 3） ----------

    @Test
    fun autoFpsSpeedNotJudgedByPlaceholderFps() {
        // autoFps 占位 fps=15、speed=3：validate 不拿占位值误判，
        // 生效帧率解析后由 MediaProcessor 用同一纯函数复检
        assertTrue(
            config(
                ffmpeg = AppConfig.FFmpegConfig(fps = 15, autoFpsFromSource = true),
                gifski = AppConfig.GifskiConfig(speed = 3f)
            ).isValid()
        )
        // 生效 24fps × 3x = 72 > 50：复检明确报错
        assertTrue(AppConfig.speedValidationError(24, 3f) != null)
        // 生效 15fps × 3x = 45 合法，不误伤低帧率源
        assertEquals(null, AppConfig.speedValidationError(15, 3f))
        assertEquals(null, AppConfig.speedValidationError(25, 2f))
        assertTrue(AppConfig.speedValidationError(30, 2f) != null)
    }

    // ---------- validate 与滑杆范围统一（补查 4/5/8） ----------

    @Test
    fun sliderBoundaryValuesAreValid() {
        // 滑杆能选到的极值必合法（含旧 validate 误拒的 contrast<0.5、gamma<0.2）
        fun withColor(c: AppConfig.FFmpegConfig.ColorAdjustConfig) = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(colorAdjustEnabled = true, colorAdjust = c)
            )
        )
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(contrast = 0f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(contrast = 0.2f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(contrast = 3f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gamma = 0.1f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gamma = 3f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(brightness = -1f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(brightness = 1f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(saturation = 0f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(saturation = 3f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(hue = -180f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(hue = 180f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gain = 0f)).isValid())
        assertTrue(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gain = 3f)).isValid())
        assertFalse(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(contrast = -0.01f)).isValid())
        assertFalse(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gamma = 0.09f)).isValid())
        assertFalse(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(brightness = 1.01f)).isValid())
        assertFalse(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(hue = 181f)).isValid())
        assertFalse(withColor(AppConfig.FFmpegConfig.ColorAdjustConfig(gain = 3.01f)).isValid())
    }

    @Test
    fun denoiseSharpenGradfunBoundaries() {
        fun withFilters(f: AppConfig.FFmpegConfig.FilterConfig) =
            config(ffmpeg = AppConfig.FFmpegConfig(filters = f))
        // 降噪空间 0-10、时域 0-15（hqdn3d 量级）
        assertTrue(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                        lumaSpatial = 0f, chromaSpatial = 10f,
                        lumaTemporal = 15f, chromaTemporal = 0f
                    )
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(lumaSpatial = 10.5f)
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(lumaTemporal = 15.5f)
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(lumaSpatial = -0.5f)
                )
            ).isValid()
        )
        // 锐化尺寸 3-11 奇数（1 不再合法）、强度 0-2
        assertTrue(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(
                        lumaSizeX = 3, lumaSizeY = 11, lumaAmount = 0f,
                        chromaSizeX = 11, chromaSizeY = 3, chromaAmount = 2f
                    )
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(lumaSizeX = 1)
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(lumaSizeX = 13)
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(lumaAmount = 2.1f)
                )
            ).isValid()
        )
        // gradfun 强度 0.6-16、半径 8-32（开启时）
        assertTrue(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = true, gradfunStrength = 0.6f, gradfunRadius = 8
                )
            ).isValid()
        )
        assertTrue(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(
                    gradfun = true, gradfunStrength = 16f, gradfunRadius = 32
                )
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(gradfun = true, gradfunStrength = 0.5f)
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(gradfun = true, gradfunRadius = 7)
            ).isValid()
        )
        assertFalse(
            withFilters(
                AppConfig.FFmpegConfig.FilterConfig(gradfun = true, gradfunRadius = 33)
            ).isValid()
        )
        // speed 边界
        assertTrue(config(gifski = AppConfig.GifskiConfig(speed = 0.5f)).isValid())
        assertTrue(
            config(
                ffmpeg = AppConfig.FFmpegConfig(fps = 5),
                gifski = AppConfig.GifskiConfig(speed = 3f)
            ).isValid()
        )
    }

    // ---------- alignToStep ----------

    @Test
    fun alignToStepAlignsFromMinOriginAndClampsInward() {
        // 锐化尺寸 3-11 步 2：旧版输入 10→10 不对齐、11→12 越界均崩
        assertEquals(11f, AppConfig.alignToStep(10f, 3f, 11f, 2f), 0f)
        assertEquals(11f, AppConfig.alignToStep(11f, 3f, 11f, 2f), 0f)
        assertEquals(11f, AppConfig.alignToStep(12f, 3f, 11f, 2f), 0f)
        assertEquals(3f, AppConfig.alignToStep(2f, 3f, 11f, 2f), 0f)
        assertEquals(3f, AppConfig.alignToStep(1f, 3f, 11f, 2f), 0f)
        assertEquals(5f, AppConfig.alignToStep(5f, 3f, 11f, 2f), 0f)
        assertEquals(7f, AppConfig.alignToStep(6f, 3f, 11f, 2f), 0f)
        // 分辨率 240-1080 步 40（原点 240）
        assertEquals(240f, AppConfig.alignToStep(250f, 240f, 1080f, 40f), 0f)
        assertEquals(280f, AppConfig.alignToStep(270f, 240f, 1080f, 40f), 0f)
        assertEquals(1080f, AppConfig.alignToStep(1080f, 240f, 1080f, 40f), 0f)
        assertEquals(1080f, AppConfig.alignToStep(4096f, 240f, 1080f, 40f), 0f)
        assertEquals(240f, AppConfig.alignToStep(0f, 240f, 1080f, 40f), 0f)
        // lossy 0-100 步 10：55 对齐到 60，不再出现对话框步 5 的 55
        assertEquals(60f, AppConfig.alignToStep(55f, 0f, 100f, 10f), 0f)
        assertEquals(50f, AppConfig.alignToStep(54f, 0f, 100f, 10f), 0f)
        assertEquals(100f, AppConfig.alignToStep(999f, 0f, 100f, 10f), 0f)
        // quality 50-100 步 5（原点 50）
        assertEquals(50f, AppConfig.alignToStep(52f, 50f, 100f, 5f), 0f)
        assertEquals(55f, AppConfig.alignToStep(53f, 50f, 100f, 5f), 0f)
        // 小数步长
        assertEquals(0.3f, AppConfig.alignToStep(0.26f, 0f, 1f, 0.1f), 0.0001f)
        assertEquals(0.6f, AppConfig.alignToStep(0.1f, 0.6f, 16f, 0.1f), 0.0001f)
        assertEquals(16f, AppConfig.alignToStep(99f, 0.6f, 16f, 0.1f), 0.0001f)
        assertEquals(0.1f, AppConfig.alignToStep(0.05f, 0.1f, 3f, 0.01f), 0.0001f)
        assertEquals(-1f, AppConfig.alignToStep(-5f, -1f, 1f, 0.01f), 0f)
        // max 本身不对齐时向内对齐，不取 max
        assertEquals(9f, AppConfig.alignToStep(10f, 3f, 10f, 2f), 0f)
        // 非有限与非法步长
        assertEquals(3f, AppConfig.alignToStep(Float.NaN, 3f, 11f, 2f), 0f)
        assertEquals(11f, AppConfig.alignToStep(Float.POSITIVE_INFINITY, 3f, 11f, 2f), 0f)
        assertEquals(3f, AppConfig.alignToStep(Float.NEGATIVE_INFINITY, 3f, 11f, 2f), 0f)
        assertEquals(5f, AppConfig.alignToStep(5f, 0f, 10f, 0f), 0f)
        assertEquals(10f, AppConfig.alignToStep(99f, 0f, 10f, 0f), 0f)
    }

    // ---------- sanitized ----------

    @Test
    fun sanitizedClampsLegacyOutOfRangeValues() {
        // 旧 prefs 典型越界：fps=60、宽=4096、线程=32 曾让设置页永久打不开
        val c = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(fps = 60, resolution = 4096, threads = 32),
            gifski = AppConfig.GifskiConfig(
                quality = 0, motionQuality = 0, repeat = 99,
                lossyQuality = 55, speed = Float.NaN
            )
        ).sanitized()
        assertEquals(30, c.ffmpeg.fps)
        assertEquals(1080, c.ffmpeg.resolution)
        assertEquals(8, c.ffmpeg.threads)
        assertEquals(50, c.gifski.quality)
        assertEquals(50, c.gifski.motionQuality)
        assertEquals(10, c.gifski.repeat)
        assertEquals(60, c.gifski.lossyQuality)
        assertEquals(1f, c.gifski.speed, 0f)
        assertTrue(c.isValid())
    }

    @Test
    fun sanitizedAlignsFiltersAndFallsBackOnNonFinite() {
        val c = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                        lumaSpatial = 99f, chromaSpatial = Float.NaN,
                        lumaTemporal = -1f, chromaTemporal = 4.26f
                    ),
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(
                        lumaSizeX = 1, lumaSizeY = 10, lumaAmount = Float.NaN,
                        chromaSizeX = 99, chromaSizeY = 4, chromaAmount = 9f
                    ),
                    debandEnabled = true,
                    deband = AppConfig.FFmpegConfig.DebandConfig(
                        threshold = 2f, range = 64, grain = 999
                    ),
                    colorAdjustEnabled = true,
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                        brightness = Float.NaN, contrast = 0.2f, saturation = 9f,
                        gamma = 0.05f, hue = 999f, gain = -1f
                    ),
                    gradfunStrength = 0.1f,
                    gradfunRadius = 99
                ),
                cropLeft = 0.8f, cropRight = 0.2f
            ),
            gifski = AppConfig.GifskiConfig(speed = 99f)
        ).sanitized()
        val f = c.ffmpeg.filters
        assertEquals(10f, f.denoise.lumaSpatial, 0f)
        assertEquals(
            AppConfig.FFmpegConfig.DenoiseConfig().chromaSpatial,
            f.denoise.chromaSpatial, 0f
        )
        assertEquals(0f, f.denoise.lumaTemporal, 0f)
        assertEquals(4.5f, f.denoise.chromaTemporal, 0.0001f)
        assertEquals(3, f.sharpen.lumaSizeX)
        assertEquals(11, f.sharpen.lumaSizeY)
        assertEquals(
            AppConfig.FFmpegConfig.SharpenConfig().lumaAmount,
            f.sharpen.lumaAmount, 0f
        )
        assertEquals(11, f.sharpen.chromaSizeX)
        assertEquals(5, f.sharpen.chromaSizeY)
        assertEquals(2f, f.sharpen.chromaAmount, 0f)
        assertEquals(0.5f, f.deband.threshold, 0f)
        assertEquals(20, f.deband.range)
        assertEquals(100, f.deband.grain)
        assertEquals(
            AppConfig.FFmpegConfig.ColorAdjustConfig().brightness,
            f.colorAdjust.brightness, 0f
        )
        assertEquals(0.2f, f.colorAdjust.contrast, 0.0001f)
        assertEquals(3f, f.colorAdjust.saturation, 0f)
        assertEquals(0.1f, f.colorAdjust.gamma, 0.0001f)
        assertEquals(180f, f.colorAdjust.hue, 0f)
        assertEquals(0f, f.colorAdjust.gain, 0f)
        assertEquals(0.6f, f.gradfunStrength, 0.0001f)
        assertEquals(32, f.gradfunRadius)
        assertEquals(3f, c.gifski.speed, 0f)
        // 裁剪顺序颠倒回退全幅
        assertEquals(0f, c.ffmpeg.cropLeft, 0f)
        assertEquals(1f, c.ffmpeg.cropRight, 0f)
        // fps 默认 15 × speed 3 = 45 合法
        assertTrue(c.isValid())
    }

    @Test
    fun sanitizedKeepsDefaultsAndDisabledFiltersAndIsIdempotent() {
        assertEquals(AppConfig(), AppConfig().sanitized())
        val disabled = AppConfig().sanitized()
        assertFalse(disabled.ffmpeg.filters.denoiseEnabled)
        assertFalse(disabled.ffmpeg.filters.sharpenEnabled)
        assertFalse(disabled.ffmpeg.filters.debandEnabled)
        assertFalse(disabled.ffmpeg.filters.colorAdjustEnabled)
        val messy = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                fps = 7, resolution = 333, threads = 3,
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(chromaAmount = 0.25f)
                )
            )
        ).sanitized()
        assertEquals(320, messy.ffmpeg.resolution)
        assertEquals(messy, messy.sanitized())
        assertTrue(messy.isValid())
    }

    // ---------- encodeState / decodeState（设置页状态保存） ----------

    @Test
    fun encodeDecodeStateRoundTrips() {
        val original = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                fps = 24, resolution = 720, useOriginalResolution = true,
                threads = 6,
                scaleAlgorithm = AppConfig.FFmpegConfig.ScaleAlgorithm.LANCZOS,
                zscaleDither = AppConfig.FFmpegConfig.ZscaleDither.ORDERED,
                autoFpsFromSource = true,
                aspectRatio = AppConfig.FFmpegConfig.AspectRatio.RATIO_9_16,
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoiseEnabled = true,
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                        lumaSpatial = 3.5f, chromaSpatial = 2f,
                        lumaTemporal = 4.5f, chromaTemporal = 1f
                    ),
                    sharpenEnabled = true,
                    sharpen = AppConfig.FFmpegConfig.SharpenConfig(
                        lumaSizeX = 7, lumaSizeY = 5, lumaAmount = 0.8f,
                        chromaSizeX = 3, chromaSizeY = 3, chromaAmount = 0.3f
                    ),
                    debandEnabled = true,
                    deband = AppConfig.FFmpegConfig.DebandConfig(
                        threshold = 0.35f, range = 12, grain = 20
                    ),
                    colorAdjustEnabled = true,
                    colorAdjust = AppConfig.FFmpegConfig.ColorAdjustConfig(
                        brightness = 0.05f, contrast = 1.2f, saturation = 0.9f,
                        gamma = 1.1f, hue = 15f, gain = 1.05f
                    ),
                    gradfun = false, gradfunStrength = 2.5f, gradfunRadius = 16
                ),
                cropLeft = 0.1f, cropTop = 0.2f, cropRight = 0.9f, cropBottom = 0.8f
            ),
            gifski = AppConfig.GifskiConfig(
                quality = 85, motionQuality = 75, repeat = 3,
                fastMode = true, lossyQuality = 80, speed = 1.5f
            )
        )
        assertEquals(original, AppConfig.decodeState(AppConfig.encodeState(original)))
        // 关闭的滤镜往返后仍关闭且子参数保留
        val defaults = AppConfig()
        assertEquals(defaults, AppConfig.decodeState(AppConfig.encodeState(defaults)))
        val disabledCustom = AppConfig(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(
                        lumaSpatial = 5f, chromaSpatial = 4f,
                        lumaTemporal = 6f, chromaTemporal = 4.5f
                    ),
                    deband = AppConfig.FFmpegConfig.DebandConfig(
                        threshold = 0.25f, range = 8, grain = 10
                    )
                )
            )
        )
        assertEquals(
            disabledCustom,
            AppConfig.decodeState(AppConfig.encodeState(disabledCustom))
        )
    }

    @Test
    fun decodeStateFallsBackOnMissingOrGarbageValues() {
        assertEquals(AppConfig(), AppConfig.decodeState(emptyMap()))
        val decoded = AppConfig.decodeState(
            mapOf(
                "fps" to "999", "resolution" to "abc", "speed" to "NaN",
                "scaleAlgorithm" to "NOPE", "denoiseEnabled" to "yes",
                "sharpenEnabled" to "true", "sharpenLumaSizeX" to "1"
            )
        )
        assertEquals(30, decoded.ffmpeg.fps)
        assertEquals(AppConfig().ffmpeg.resolution, decoded.ffmpeg.resolution)
        assertEquals(1f, decoded.gifski.speed, 0f)
        assertEquals(
            AppConfig.FFmpegConfig.ScaleAlgorithm.ZSCALE_SPLINE36,
            decoded.ffmpeg.scaleAlgorithm
        )
        assertFalse(decoded.ffmpeg.filters.denoiseEnabled)
        assertTrue(decoded.ffmpeg.filters.sharpenEnabled)
        assertEquals(3, decoded.ffmpeg.filters.sharpen.lumaSizeX)
        assertTrue(decoded.isValid())
    }

    @Test
    fun visibleSourceSizeAtLeast2ForTinyCrop() {
        // 极小裁剪框可见尺寸至少 2，不再返回 0（G2b）
        val visible = AppConfig.visibleSourceSize(
            AppConfig.FFmpegConfig(
                cropLeft = 0.999f, cropTop = 0.999f,
                cropRight = 1f, cropBottom = 1f
            ),
            1280, 720
        )
        assertEquals(2 to 2, visible)
    }

}
