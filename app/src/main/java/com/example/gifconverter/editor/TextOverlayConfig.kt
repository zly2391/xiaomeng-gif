package com.example.gifconverter.editor

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 剪辑文字叠加配置（纯数据 + 纯函数，无 Android 依赖，可单测）。
 *
 * 坐标与尺寸全部相对化，保证预览与导出一致：
 * - [sizePercent]：字号占输出宽度的百分比（6 = 输出宽的 6%）；
 * - [posX]/[posY]：文字块在导出画面中的相对位置 0..1，
 *   0 = 贴左/上边，0.5 = 居中，1 = 贴右/下边
 *   （与 FFmpeg overlay 的 (main_w-overlay_w)*posX 表达式同一口径）；
 * - [colorArgb]/[strokeColorArgb]：ARGB 整数，alpha 通道忽略，
 *   实际不透明度由 [opacity] 控制。
 *
 * 文字是单次剪辑内容，只随编辑结果回传主页用于本次转换，
 * 不写入设置持久化，避免污染下一个视频的默认参数。
 */
data class TextOverlayConfig(
    val text: String = "",
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val strokeEnabled: Boolean = true,
    val strokeColorArgb: Int = 0xFF000000.toInt(),
    val bold: Boolean = true,
    val sizePercent: Float = DEFAULT_SIZE_PERCENT,
    val posX: Float = 0.5f,
    val posY: Float = 0.92f,
    val opacity: Float = 1f
) {
    /** 有实际文字内容才叠加；空/纯空白 = 无文字，导出管线与旧版完全一致 */
    val isActive: Boolean get() = text.isNotBlank()

    /** 钳制全部字段到合法范围（非有限值回退默认），入口防御用 */
    fun sanitized(): TextOverlayConfig = copy(
        text = text.take(MAX_TEXT_LENGTH),
        sizePercent = sizePercent.finiteOr(DEFAULT_SIZE_PERCENT)
            .coerceIn(MIN_SIZE_PERCENT, MAX_SIZE_PERCENT),
        posX = posX.finiteOr(0.5f).coerceIn(0f, 1f),
        posY = posY.finiteOr(0.92f).coerceIn(0f, 1f),
        opacity = opacity.finiteOr(1f).coerceIn(MIN_OPACITY, 1f)
    )

    /**
     * 给定输出宽度（像素）时的字号像素值：严格按比例（阶段6 G23
     * 去掉旧 8px 下限——小输出宽时 8px 下限破坏预览/导出比例，
     * 预览宽与导出宽不同会一处触发下限一处不触发）；只保留 1px
     * 防零下限，字号过小由 sizePercent 下限保证。
     */
    fun fontSizePx(outputWidth: Int): Float =
        max(1f, outputWidth * sanitized().sizePercent / 100f)

    /**
     * FFmpeg overlay 滤镜串（不含输入/输出标签）：
     * 位置用 main/overlay 尺寸表达式，导出画面多大都按相对位置落点，
     * 不依赖预先算出输出高度。单帧 PNG 输入 + eof_action=repeat：
     * 最后一帧（唯一帧）重复叠加到主视频结束，时长由主输入决定，
     * 不用 -loop 1（无限流 + shortest 在零帧片段时会挂死）。
     */
    fun overlayFilter(): String {
        val s = sanitized()
        val x = String.format(Locale.US, "%.4f", s.posX)
        val y = String.format(Locale.US, "%.4f", s.posY)
        return "overlay=x='(main_w-overlay_w)*$x':y='(main_h-overlay_h)*$y'" +
            ":eof_action=repeat"
    }

    /** 预估缓存键片段：任一文字参数变化都使抽样预估失效；无文字返回空串 */
    fun cacheKeyPart(): String {
        if (!isActive) return ""
        val s = sanitized()
        return "text[${s.text}|${s.colorArgb}|${s.strokeEnabled}|${s.strokeColorArgb}" +
            "|${s.bold}|${s.sizePercent}|${s.posX}|${s.posY}|${s.opacity}]"
    }

    companion object {
        const val DEFAULT_SIZE_PERCENT = 6f
        const val MIN_SIZE_PERCENT = 2.5f
        const val MAX_SIZE_PERCENT = 20f
        const val MIN_OPACITY = 0.1f
        const val MAX_TEXT_LENGTH = 200

        /**
         * 文字 Bitmap 像素预算（ARGB_8888 约 32MB）：4096 宽+20% 字号+200 字
         * 全尺寸渲染推算约 360MB 会 OOM 崩溃，超限时降采样渲染、
         * 导出侧由 FFmpeg 等比放大回原尺寸，位置比例不变。
         */
        const val MAX_BITMAP_PIXELS = 8_388_608L

        /**
         * 给定画面宽与全尺寸文字块宽高，返回不超像素预算的渲染画面宽：
         * 未超限原样返回；超限按面积比例开方缩宽（宽高同比例缩小）。
         * 入参非法原样返回 frameWidth。
         */
        /** 文字块最大高度占画面高度的比例，超出自动缩字号（G23） */
        const val MAX_BLOCK_HEIGHT_FRACTION = 0.92f

        /**
         * 文字块高超画面高上限时需要的字号缩放系数（纯函数）：
         * 未超限或入参非法返回 1；超限返回 cap/blockHeight（<1），
         * 渲染侧按此系数缩字号重排，整块文字完整落在画面内，
         * 不再被 overlay 裁掉上下行。
         */
        fun fontScaleForBlockHeight(blockHeightPx: Int, frameHeightPx: Int): Float {
            if (blockHeightPx <= 0 || frameHeightPx <= 0) return 1f
            val cap = frameHeightPx * MAX_BLOCK_HEIGHT_FRACTION
            return if (blockHeightPx <= cap) 1f else cap / blockHeightPx
        }

        fun budgetedRenderWidth(
            frameWidth: Int,
            bitmapWidth: Int,
            bitmapHeight: Int,
            maxPixels: Long = MAX_BITMAP_PIXELS
        ): Int {
            if (frameWidth <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0 ||
                maxPixels <= 0L
            ) {
                return frameWidth
            }
            val pixels = bitmapWidth.toLong() * bitmapHeight.toLong()
            if (pixels <= maxPixels) return frameWidth
            val scale = kotlin.math.sqrt(maxPixels.toDouble() / pixels.toDouble())
            return (frameWidth * scale).toInt().coerceIn(16, frameWidth)
        }

        /** 预设色板（ARGB）：白黑 + 常用高饱和色，描边开时任何背景可读 */
        val PALETTE: List<Int> = listOf(
            0xFFFFFFFF, 0xFF000000, 0xFFFF3B30, 0xFFFF9500,
            0xFFFFCC00, 0xFF34C759, 0xFF00C7BE, 0xFF32ADE6,
            0xFF007AFF, 0xFF5856D6, 0xFFAF52DE, 0xFFFF2D55,
            0xFFFF6482, 0xFFA2845E, 0xFF8E8E93, 0xFF64D2FF
        ).map { it.toInt() }

        /** 九宫格位置（posX to posY），行优先：上/中/下 × 左/中/右 */
        val NINE_GRID: List<Pair<Float, Float>> = listOf(
            0.04f to 0.04f, 0.5f to 0.04f, 0.96f to 0.04f,
            0.04f to 0.5f, 0.5f to 0.5f, 0.96f to 0.5f,
            0.04f to 0.96f, 0.5f to 0.96f, 0.96f to 0.96f
        )

        private fun Float.finiteOr(fallback: Float): Float =
            if (isFinite()) this else fallback

        /** ARGB → #RRGGBB 显示 */
        fun hexOf(argb: Int): String =
            String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

        /** 解析 #RRGGBB / RRGGBB / #AARRGGBB，非法返回 null */
        fun parseHex(text: String): Int? {
            val cleaned = text.trim().removePrefix("#")
            if (cleaned.length != 6 && cleaned.length != 8) return null
            val value = cleaned.toLongOrNull(16) ?: return null
            return if (cleaned.length == 6) {
                (0xFF000000L or value).toInt()
            } else {
                value.toInt()
            }
        }

        /** ARGB → HSV（h 0..360，s/v 0..1），纯函数实现不依赖 android.graphics.Color */
        fun argbToHsv(argb: Int): FloatArray {
            val r = ((argb shr 16) and 0xFF) / 255f
            val g = ((argb shr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val h = when {
                delta == 0f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * ((b - r) / delta + 2f)
                else -> 60f * ((r - g) / delta + 4f)
            }.let { if (it < 0f) it + 360f else it }
            val s = if (maxC == 0f) 0f else delta / maxC
            return floatArrayOf(h, s, maxC)
        }

        /** HSV（h 0..360，s/v 0..1）→ 不透明 ARGB */
        fun hsvToArgb(h: Float, s: Float, v: Float): Int {
            val hue = ((h % 360f) + 360f) % 360f
            val sat = s.coerceIn(0f, 1f)
            val value = v.coerceIn(0f, 1f)
            val c = value * sat
            val x = c * (1f - abs((hue / 60f) % 2f - 1f))
            val m = value - c
            val (r, g, b) = when {
                hue < 60f -> Triple(c, x, 0f)
                hue < 120f -> Triple(x, c, 0f)
                hue < 180f -> Triple(0f, c, x)
                hue < 240f -> Triple(0f, x, c)
                hue < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            return (0xFF shl 24) or
                (((r + m) * 255f).roundToInt() shl 16) or
                (((g + m) * 255f).roundToInt() shl 8) or
                ((b + m) * 255f).roundToInt()
        }

        /**
         * 相对位置 → 像素左上角：与 overlay 表达式同口径，
         * left = (frameW - blockW) * posX。预览与单测共用。
         */
        fun blockLeftPx(frameWidth: Int, blockWidth: Int, posX: Float): Float =
            (frameWidth - blockWidth) * posX.coerceIn(0f, 1f)

        fun blockTopPx(frameHeight: Int, blockHeight: Int, posY: Float): Float =
            (frameHeight - blockHeight) * posY.coerceIn(0f, 1f)

        /** 拖动后由像素左上角反推相对位置（帧/块尺寸非法时回退 0.5） */
        fun posFromBlockLeftPx(frameWidth: Int, blockWidth: Int, leftPx: Float): Float {
            val range = frameWidth - blockWidth
            if (range <= 0) return 0.5f
            return (leftPx / range).coerceIn(0f, 1f)
        }

        fun posFromBlockTopPx(frameHeight: Int, blockHeight: Int, topPx: Float): Float {
            val range = frameHeight - blockHeight
            if (range <= 0) return 0.5f
            return (topPx / range).coerceIn(0f, 1f)
        }

        /**
         * 双指捏合字号：以捏合开始时的字号与指距为基准按比例缩放，
         * 钳制到滑杆同一范围 2.5–20%；指距非法（<=0/非有限）时保持原字号，
         * 避免两指重合或异常事件造成跳变。
         */
        fun pinchSizePercent(
            startSizePercent: Float,
            startSpanPx: Float,
            currentSpanPx: Float
        ): Float {
            val start = startSizePercent.finiteOr(DEFAULT_SIZE_PERCENT)
                .coerceIn(MIN_SIZE_PERCENT, MAX_SIZE_PERCENT)
            if (!startSpanPx.isFinite() || !currentSpanPx.isFinite() ||
                startSpanPx <= 0f || currentSpanPx <= 0f
            ) {
                return start
            }
            return (start * currentSpanPx / startSpanPx)
                .coerceIn(MIN_SIZE_PERCENT, MAX_SIZE_PERCENT)
        }

        /** 文字块中心在画面内的像素坐标 [centerX, centerY]（相对画面左上角） */
        fun blockCenterPx(
            frameWidth: Int, frameHeight: Int,
            blockWidth: Int, blockHeight: Int,
            posX: Float, posY: Float
        ): FloatArray = floatArrayOf(
            blockLeftPx(frameWidth, blockWidth, posX) + blockWidth / 2f,
            blockTopPx(frameHeight, blockHeight, posY) + blockHeight / 2f
        )

        /**
         * 由目标中心像素坐标反推相对位置 [posX, posY]：捏合缩放时
         * 块尺寸变化但中心锚定不动（或随捏合中点平移），位置随之修正；
         * 结果钳制 0..1，文字块不拖出画面（块大于画面时居中）。
         */
        fun posForBlockCenter(
            frameWidth: Int, frameHeight: Int,
            blockWidth: Int, blockHeight: Int,
            centerXPx: Float, centerYPx: Float
        ): FloatArray = floatArrayOf(
            posFromBlockLeftPx(frameWidth, blockWidth, centerXPx - blockWidth / 2f),
            posFromBlockTopPx(frameHeight, blockHeight, centerYPx - blockHeight / 2f)
        )

        /**
         * 导出可见画面在源画面中的相对矩形 [left, top, right, bottom]（0..1）：
         * 与 MediaProcessor 滤镜链一致——用户裁剪框生效时只按裁剪框，
         * 否则按宽高比居中裁剪；都未设置时全幅。编辑页预览用它把
         * 文字相对导出画面的位置映射回预览画面，所见即所得。
         * aspectRatio 为目标宽高比（宽/高），<=0 表示自动（不裁）。
         */
        fun visibleRectFractions(
            cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float,
            aspectRatio: Float,
            videoWidth: Int, videoHeight: Int
        ): FloatArray {
            val userCropActive = cropRight > cropLeft && cropBottom > cropTop &&
                !(cropLeft <= 0.001f && cropTop <= 0.001f &&
                    cropRight >= 0.999f && cropBottom >= 0.999f)
            if (userCropActive) {
                return floatArrayOf(
                    cropLeft.coerceIn(0f, 1f), cropTop.coerceIn(0f, 1f),
                    cropRight.coerceIn(0f, 1f), cropBottom.coerceIn(0f, 1f)
                )
            }
            if (aspectRatio <= 0f || !aspectRatio.isFinite() ||
                videoWidth <= 0 || videoHeight <= 0
            ) {
                return floatArrayOf(0f, 0f, 1f, 1f)
            }
            val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()
            return if (videoRatio > aspectRatio) {
                // 视频更宽：左右居中裁
                val visibleWidthFraction = aspectRatio / videoRatio
                val left = (1f - visibleWidthFraction) / 2f
                floatArrayOf(left, 0f, left + visibleWidthFraction, 1f)
            } else {
                val visibleHeightFraction = videoRatio / aspectRatio
                val top = (1f - visibleHeightFraction) / 2f
                floatArrayOf(0f, top, 1f, top + visibleHeightFraction)
            }
        }
    }
}
