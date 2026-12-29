package com.example.gifconverter.editor

import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.estimator.SampleEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextOverlayConfigTest {

    @Test
    fun emptyTextIsInactive() {
        assertFalse(TextOverlayConfig().isActive)
        assertFalse(TextOverlayConfig(text = "   \n ").isActive)
        assertTrue(TextOverlayConfig(text = "你好").isActive)
    }

    @Test
    fun sanitizedClampsAndHandlesNonFinite() {
        val cfg = TextOverlayConfig(
            text = "x".repeat(500),
            sizePercent = Float.NaN,
            posX = 2f,
            posY = -1f,
            opacity = Float.POSITIVE_INFINITY
        ).sanitized()
        assertEquals(TextOverlayConfig.MAX_TEXT_LENGTH, cfg.text.length)
        assertEquals(TextOverlayConfig.DEFAULT_SIZE_PERCENT, cfg.sizePercent, 0f)
        assertEquals(1f, cfg.posX, 0f)
        assertEquals(0f, cfg.posY, 0f)
        assertEquals(1f, cfg.opacity, 0f)
        assertEquals(
            TextOverlayConfig.MAX_SIZE_PERCENT,
            TextOverlayConfig(sizePercent = 99f).sanitized().sizePercent, 0f
        )
        assertEquals(
            TextOverlayConfig.MIN_OPACITY,
            TextOverlayConfig(opacity = 0f).sanitized().opacity, 0f
        )
    }

    @Test
    fun fontSizeScalesWithOutputWidth() {
        val cfg = TextOverlayConfig(text = "a", sizePercent = 6f)
        assertEquals(28.8f, cfg.fontSizePx(480), 0.01f)
        assertEquals(57.6f, cfg.fontSizePx(960), 0.01f)
        // 极小输出宽保底 8px
        assertEquals(8f, cfg.fontSizePx(100), 0f)
    }

    @Test
    fun overlayFilterUsesRelativePositionAndRepeat() {
        val filter = TextOverlayConfig(text = "a", posX = 0.5f, posY = 0.92f)
            .overlayFilter()
        assertEquals(
            "overlay=x='(main_w-overlay_w)*0.5000'" +
                ":y='(main_h-overlay_h)*0.9200':eof_action=repeat",
            filter
        )
        // 越界位置先钳制再拼串
        assertTrue(
            TextOverlayConfig(text = "a", posX = 5f).overlayFilter()
                .contains("*1.0000")
        )
    }

    @Test
    fun relativePositionPixelMappingRoundTrips() {
        // 居中：(640-100)*0.5=270；贴右：540；贴左：0
        assertEquals(270f, TextOverlayConfig.blockLeftPx(640, 100, 0.5f), 0f)
        assertEquals(540f, TextOverlayConfig.blockLeftPx(640, 100, 1f), 0f)
        assertEquals(0f, TextOverlayConfig.blockLeftPx(640, 100, 0f), 0f)
        assertEquals(
            0.5f,
            TextOverlayConfig.posFromBlockLeftPx(640, 100, 270f), 0.001f
        )
        assertEquals(
            1f,
            TextOverlayConfig.posFromBlockTopPx(360, 60, 9999f), 0f
        )
        // 块比画面还大时回退居中，不除零
        assertEquals(
            0.5f,
            TextOverlayConfig.posFromBlockLeftPx(100, 200, 10f), 0f
        )
    }

    @Test
    fun hexFormatAndParse() {
        assertEquals("#FF3B30", TextOverlayConfig.hexOf(0xFFFF3B30.toInt()))
        assertEquals("#FFFFFF", TextOverlayConfig.hexOf(0xFFFFFFFF.toInt()))
        assertEquals(0xFFFF3B30.toInt(), TextOverlayConfig.parseHex("#FF3B30"))
        assertEquals(0xFFFF3B30.toInt(), TextOverlayConfig.parseHex("ff3b30"))
        assertEquals(0x80FF3B30.toInt(), TextOverlayConfig.parseHex("#80FF3B30"))
        assertNull(TextOverlayConfig.parseHex("#12345"))
        assertNull(TextOverlayConfig.parseHex("not-a-color"))
        assertNull(TextOverlayConfig.parseHex(""))
    }

    @Test
    fun hsvRoundTrip() {
        // 纯红/绿/蓝/白/黑往返
        listOf(
            0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFF9500.toInt(),
            0xFF32ADE6.toInt()
        ).forEach { argb ->
            val hsv = TextOverlayConfig.argbToHsv(argb)
            val back = TextOverlayConfig.hsvToArgb(hsv[0], hsv[1], hsv[2])
            assertEquals(
                "roundtrip ${TextOverlayConfig.hexOf(argb)}",
                argb, back
            )
        }
        val redHsv = TextOverlayConfig.argbToHsv(0xFFFF0000.toInt())
        assertEquals(0f, redHsv[0], 0.5f)
        assertEquals(1f, redHsv[1], 0.01f)
        assertEquals(1f, redHsv[2], 0.01f)
    }

    @Test
    fun paletteAndNineGridShape() {
        assertTrue(TextOverlayConfig.PALETTE.size >= 12)
        assertEquals(
            TextOverlayConfig.PALETTE.size,
            TextOverlayConfig.PALETTE.toSet().size
        )
        assertEquals(9, TextOverlayConfig.NINE_GRID.size)
        assertEquals(0.5f to 0.5f, TextOverlayConfig.NINE_GRID[4])
    }

    @Test
    fun visibleRectFractionsCropAndAspect() {
        // 用户裁剪框优先
        val crop = TextOverlayConfig.visibleRectFractions(
            0.1f, 0.2f, 0.9f, 0.8f, 1f, 720, 1280
        )
        assertEquals(0.1f, crop[0], 0.001f)
        assertEquals(0.8f, crop[3], 0.001f)
        // 无裁剪无宽高比 = 全幅
        val full = TextOverlayConfig.visibleRectFractions(
            0f, 0f, 1f, 1f, 0f, 720, 1280
        )
        assertTrue(full.contentEquals(floatArrayOf(0f, 0f, 1f, 1f)))
        // 竖屏 9:16 裁 1:1：上下居中裁，可见高占 9/16
        val square = TextOverlayConfig.visibleRectFractions(
            0f, 0f, 1f, 1f, 1f, 720, 1280
        )
        assertEquals(0f, square[0], 0.001f)
        assertEquals(1f, square[2], 0.001f)
        assertEquals((1f - 9f / 16f) / 2f, square[1], 0.001f)
        assertEquals(1f - (1f - 9f / 16f) / 2f, square[3], 0.001f)
        // 横屏 16:9 裁 1:1：左右居中裁
        val landscape = TextOverlayConfig.visibleRectFractions(
            0f, 0f, 1f, 1f, 1f, 1280, 720
        )
        assertEquals((1f - 9f / 16f) / 2f, landscape[0], 0.001f)
        assertEquals(0f, landscape[1], 0.001f)
    }

    @Test
    fun cacheKeyIncludesTextParams() {
        val ffmpeg = AppConfig.FFmpegConfig()
        val gifski = AppConfig.GifskiConfig()
        val segments = listOf(TimeRange(0, 5000))
        val base = SampleEstimator.cacheKey("uri", segments, ffmpeg, gifski)
        val noText = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski, TextOverlayConfig()
        )
        val withText = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski,
            TextOverlayConfig(text = "你好")
        )
        val otherColor = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski,
            TextOverlayConfig(text = "你好", colorArgb = 0xFFFF0000.toInt())
        )
        val otherPos = SampleEstimator.cacheKey(
            "uri", segments, ffmpeg, gifski,
            TextOverlayConfig(text = "你好", posY = 0.1f)
        )
        // 无文字与旧键口径一致（多一个空段不影响失效语义），有文字必不同
        assertTrue(base != withText)
        assertTrue(noText != withText)
        assertTrue(withText != otherColor)
        assertTrue(withText != otherPos)
        assertEquals("", TextOverlayConfig().cacheKeyPart())
    }
}
