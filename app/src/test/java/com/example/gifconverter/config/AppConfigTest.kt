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
}
