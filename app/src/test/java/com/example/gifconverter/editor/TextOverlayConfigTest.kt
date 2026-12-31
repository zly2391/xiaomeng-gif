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
        // 严格按比例（阶段6 G23 去 8px 下限，预览/导出比例一致）
        assertEquals(6f, cfg.fontSizePx(100), 0.01f)
        assertEquals(1f, cfg.fontSizePx(10), 0f)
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

    @Test
    fun pinchSizePercentScalesAndClamps() {
        // 指距翻倍字号翻倍、减半字号减半
        assertEquals(12f, TextOverlayConfig.pinchSizePercent(6f, 200f, 400f), 0.001f)
        assertEquals(3f, TextOverlayConfig.pinchSizePercent(6f, 200f, 100f), 0.001f)
        assertEquals(6f, TextOverlayConfig.pinchSizePercent(6f, 200f, 200f), 0.001f)
        // 钳制到滑杆同一范围 2.5–20
        assertEquals(
            TextOverlayConfig.MAX_SIZE_PERCENT,
            TextOverlayConfig.pinchSizePercent(6f, 100f, 10000f), 0.001f
        )
        assertEquals(
            TextOverlayConfig.MIN_SIZE_PERCENT,
            TextOverlayConfig.pinchSizePercent(6f, 10000f, 1f), 0.001f
        )
        // 指距非法保持原字号，不跳变
        assertEquals(6f, TextOverlayConfig.pinchSizePercent(6f, 0f, 300f), 0.001f)
        assertEquals(6f, TextOverlayConfig.pinchSizePercent(6f, 200f, 0f), 0.001f)
        assertEquals(6f, TextOverlayConfig.pinchSizePercent(6f, Float.NaN, 300f), 0.001f)
        // 起始字号本身越界先钳制
        assertEquals(
            TextOverlayConfig.MAX_SIZE_PERCENT,
            TextOverlayConfig.pinchSizePercent(99f, 200f, 200f), 0.001f
        )
    }

    @Test
    fun pinchKeepsBlockCenterAnchored() {
        // 画面 1000x1000，块从 200x100 放大到 400x200，中心 (500,900) 不动
        val before = TextOverlayConfig.blockCenterPx(1000, 1000, 200, 100, 0.5f, 1f)
        assertEquals(500f, before[0], 0.001f)
        assertEquals(950f, before[1], 0.001f)
        val pos = TextOverlayConfig.posForBlockCenter(
            1000, 1000, 400, 200, before[0], before[1]
        )
        val after = TextOverlayConfig.blockCenterPx(1000, 1000, 400, 200, pos[0], pos[1])
        assertEquals(before[0], after[0], 0.001f)
        // 中心贴底时放大后块高增加，中心被边界钳制上移，块不超出画面
        assertTrue(after[1] <= 900f)
        assertEquals(1f, pos[1], 0.001f)
        // 画面中央缩放：中心严格保持
        val centerPos = TextOverlayConfig.posForBlockCenter(
            1000, 1000, 400, 200, 500f, 500f
        )
        val center = TextOverlayConfig.blockCenterPx(
            1000, 1000, 400, 200, centerPos[0], centerPos[1]
        )
        assertEquals(500f, center[0], 0.001f)
        assertEquals(500f, center[1], 0.001f)
    }

    @Test
    fun dragPositionClampsInsideFrame() {
        // 拖出左/上边界钳制为 0，拖出右/下钳制为 1
        assertEquals(0f, TextOverlayConfig.posFromBlockLeftPx(1000, 200, -500f), 0.001f)
        assertEquals(1f, TextOverlayConfig.posFromBlockLeftPx(1000, 200, 5000f), 0.001f)
        assertEquals(0f, TextOverlayConfig.posFromBlockTopPx(1000, 100, -1f), 0.001f)
        assertEquals(1f, TextOverlayConfig.posFromBlockTopPx(1000, 100, 9999f), 0.001f)
        // 块大于画面时居中
        assertEquals(0.5f, TextOverlayConfig.posFromBlockLeftPx(300, 400, 100f), 0.001f)
        // 中心反推同样钳制
        val pos = TextOverlayConfig.posForBlockCenter(1000, 1000, 200, 100, -100f, 2000f)
        assertEquals(0f, pos[0], 0.001f)
        assertEquals(1f, pos[1], 0.001f)
    }

    // ---------- 文字 Bitmap 像素预算（检查报告先修 2） ----------

    @Test
    fun budgetedRenderWidthDownscalesExtremeText() {
        // 常规尺寸未超预算：原样
        assertEquals(640, TextOverlayConfig.budgetedRenderWidth(640, 500, 100))
        // 4096 宽 + 20% 字号 + 200 字推算约 3768x24000：降采样后像素不超预算
        val reduced = TextOverlayConfig.budgetedRenderWidth(4096, 3768, 24_000)
        assertTrue(reduced < 4096)
        val scale = reduced.toDouble() / 4096
        val pixels = 3768 * scale * (24_000 * scale)
        assertTrue(pixels <= TextOverlayConfig.MAX_BITMAP_PIXELS * 1.05)
        // 入参非法原样返回
        assertEquals(640, TextOverlayConfig.budgetedRenderWidth(640, 0, 100))
        assertEquals(0, TextOverlayConfig.budgetedRenderWidth(0, 100, 100))
    }

    @Test
    fun fontScaleForBlockHeightCapsAt92Percent() {
        // 未超限不缩；超限按 cap/height 缩；非法入参不缩（G23）
        assertEquals(1f, TextOverlayConfig.fontScaleForBlockHeight(500, 1000), 0f)
        assertEquals(1f, TextOverlayConfig.fontScaleForBlockHeight(920, 1000), 0f)
        assertEquals(
            0.46f, TextOverlayConfig.fontScaleForBlockHeight(2000, 1000), 0.001f
        )
        assertEquals(1f, TextOverlayConfig.fontScaleForBlockHeight(2000, 0), 0f)
        assertEquals(1f, TextOverlayConfig.fontScaleForBlockHeight(0, 1000), 0f)
    }

}
