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
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 0)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(fps = 61)).isValid())
        assertTrue(config(ffmpeg = AppConfig.FFmpegConfig(fps = 1)).isValid())
    }

    @Test
    fun resolutionOutOfRangeIsInvalid() {
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 99)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(resolution = 4097)).isValid())
    }

    @Test
    fun gifskiQualityOutOfRangeIsInvalid() {
        assertFalse(config(gifski = AppConfig.GifskiConfig(quality = 0)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(quality = 101)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(motionQuality = 0)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(lossyQuality = -1)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(repeat = 65536)).isValid())
    }

    @Test
    fun nanAndInfiniteSpeedAreInvalid() {
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = Float.NaN)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = Float.POSITIVE_INFINITY)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = 0.4f)).isValid())
        assertFalse(config(gifski = AppConfig.GifskiConfig(speed = 3.1f)).isValid())
    }

    @Test
    fun fpsTimesSpeedAbove50IsInvalid() {
        // 30fps × 2x = 60 > GIF 上限 50
        assertFalse(
            config(
                ffmpeg = AppConfig.FFmpegConfig(fps = 30),
                gifski = AppConfig.GifskiConfig(speed = 2f)
            ).isValid()
        )
        // 25fps × 2x = 50，恰在上限内
        assertTrue(
            config(
                ffmpeg = AppConfig.FFmpegConfig(fps = 25),
                gifski = AppConfig.GifskiConfig(speed = 2f)
            ).isValid()
        )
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
                filters = AppConfig.FFmpegConfig.FilterConfig(deband = d)
            )
        )
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = Float.NaN)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(threshold = 1.1f)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 0)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(range = 65)).isValid())
        assertFalse(withDeband(AppConfig.FFmpegConfig.DebandConfig(grain = 101)).isValid())
        assertTrue(withDeband(AppConfig.FFmpegConfig.DebandConfig()).isValid())
    }

    @Test
    fun denoiseNanIsRejected() {
        val c = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(
                    denoise = AppConfig.FFmpegConfig.DenoiseConfig(lumaNoise = Float.NaN)
                )
            )
        )
        assertFalse(c.isValid())
    }

    @Test
    fun sharpenEvenSizeOrNanAmountIsRejected() {
        fun withSharpen(s: AppConfig.FFmpegConfig.SharpenConfig) = config(
            ffmpeg = AppConfig.FFmpegConfig(
                filters = AppConfig.FFmpegConfig.FilterConfig(sharpen = s)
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
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(threads = 0)).isValid())
        assertFalse(config(ffmpeg = AppConfig.FFmpegConfig(threads = 33)).isValid())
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
}
