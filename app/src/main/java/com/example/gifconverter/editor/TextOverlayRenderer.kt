package com.example.gifconverter.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.max

/**
 * 文字块渲染：应用 Canvas 把文字（含描边）渲染成透明底 Bitmap/PNG，
 * FFmpeg overlay 叠加。避开 drawtext 的 freetype+字体依赖，
 * 中文/Emoji 走系统字体，与编辑页预览共用同一渲染，保证所见即所得。
 *
 * 像素预算：全尺寸文字块超过 [TextOverlayConfig.MAX_BITMAP_PIXELS] 时
 * 按比例降采样渲染（[RenderedText.renderFrameWidth] 小于请求画面宽），
 * 预览按比例放大显示、导出由 FFmpeg scale 放大回原尺寸，
 * 位置与大小比例不变，只是极端大字长文时略糊，换取不 OOM 崩溃。
 */
object TextOverlayRenderer {

    /** 文字块最大宽度占画面宽度的比例，超出自动换行 */
    private const val MAX_WIDTH_FRACTION = 0.92f

    /** 描边宽度相对字号的比例 */
    private const val STROKE_FRACTION = 0.14f

    /** 渲染结果：Bitmap 与实际渲染所用的画面宽（降采样时小于请求宽） */
    data class RenderedText(val bitmap: Bitmap, val renderFrameWidth: Int)

    /**
     * 按画面宽度 [frameWidth] 渲染文字块 Bitmap（透明底）。
     * 字号 = frameWidth × sizePercent%，预览传预览画面宽、导出传生效输出宽，
     * 两边比例一致。无文字或渲染失败（含 OOM）返回 null，不抛 Error 崩溃。
     */
    fun renderBitmap(
        config: TextOverlayConfig,
        frameWidth: Int,
        frameHeight: Int = 0
    ): Bitmap? = renderBitmapWithInfo(config, frameWidth, frameHeight)?.bitmap

    /**
     * 同 [renderBitmap]，并带回实际渲染画面宽供调用方等比放大。
     * [frameHeight] >0 时文字块高钳到画面高 92%（阶段6 G23）：
     * 长文大字自动缩字号整块入画，不被 overlay 裁行；0 表示未知不钳。
     */
    fun renderBitmapWithInfo(
        config: TextOverlayConfig,
        frameWidth: Int,
        frameHeight: Int = 0
    ): RenderedText? {
        val cfg = config.sanitized()
        if (!cfg.isActive || frameWidth <= 0) return null
        return try {
            renderAtWidth(cfg, frameWidth, frameHeight, allowDownscale = true)
        } catch (e: OutOfMemoryError) {
            // 预算钳制之外的极端内存压力：宁可无文字/报错，不崩溃
            null
        }
    }

    private fun renderAtWidth(
        cfg: TextOverlayConfig,
        frameWidth: Int,
        frameHeight: Int,
        allowDownscale: Boolean,
        fontScale: Float = 1f
    ): RenderedText? {

        val fontSize = cfg.fontSizePx(frameWidth) * fontScale
        val maxTextWidth = max(16, (frameWidth * MAX_WIDTH_FRACTION).toInt())
        val alpha = (cfg.opacity * 255f).toInt().coerceIn(0, 255)

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontSize
            typeface = if (cfg.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // 描边与填充同宽测量，避免两遍绘制错位
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        val layout = StaticLayout.Builder
            .obtain(cfg.text, 0, cfg.text.length, paint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.08f)
            .setIncludePad(false)
            .build()

        val strokeWidth = if (cfg.strokeEnabled) {
            max(1f, fontSize * STROKE_FRACTION)
        } else {
            0f
        }
        val padding = ceil(strokeWidth).toInt() + 2

        var contentWidth = 0f
        for (i in 0 until layout.lineCount) {
            contentWidth = max(contentWidth, layout.getLineWidth(i))
        }
        val bitmapWidth = (ceil(contentWidth).toInt() + padding * 2)
            .coerceIn(1, frameWidth)
        val bitmapHeight = max(1, layout.height + padding * 2)

        // 块高超画面高上限：缩字号重排（frameWidth 不变，导出放大
        // 倍率不受影响，缩的是字号本身，预览/导出同口径）
        if (fontScale >= 1f && frameHeight > 0) {
            val scale = TextOverlayConfig.fontScaleForBlockHeight(
                bitmapHeight, frameHeight
            )
            if (scale < 1f) {
                return renderAtWidth(
                    cfg, frameWidth, frameHeight, allowDownscale,
                    fontScale = scale
                )
            }
        }

        if (allowDownscale) {
            val budgeted = TextOverlayConfig.budgetedRenderWidth(
                frameWidth, bitmapWidth, bitmapHeight
            )
            if (budgeted < frameWidth) {
                // 降采样渲染时画面高同比例缩小，块高上限口径不变
                val scaledHeight = if (frameHeight > 0) {
                    (frameHeight.toFloat() * budgeted / frameWidth).toInt()
                } else {
                    0
                }
                return renderAtWidth(
                    cfg, budgeted, scaledHeight, allowDownscale = false,
                    fontScale = fontScale
                )
            }
        }

        val bitmap = Bitmap.createBitmap(
            bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        // layout 按 maxTextWidth 居中排版，画布只截实际内容宽，水平偏移对齐
        val dx = padding - (maxTextWidth - contentWidth) / 2f
        canvas.translate(dx, padding.toFloat())

        if (cfg.strokeEnabled) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = withAlpha(cfg.strokeColorArgb, alpha)
            layout.draw(canvas)
        }
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(cfg.colorArgb, alpha)
        layout.draw(canvas)
        return RenderedText(bitmap, frameWidth)
    }

    /**
     * 渲染并写 PNG 文件（导出用）；成功返回导出侧需等比放大的倍率
     * （1 = 全尺寸，>1 = 降采样渲染、FFmpeg scale 放大回原尺寸），
     * 失败返回 null。Bitmap 用完回收。
     */
    fun renderPng(
        config: TextOverlayConfig,
        frameWidth: Int,
        output: File,
        frameHeight: Int = 0
    ): Float? {
        val rendered = renderBitmapWithInfo(config, frameWidth, frameHeight)
            ?: return null
        val bitmap = rendered.bitmap
        return try {
            FileOutputStream(output).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            if (output.isFile && output.length() > 0L) {
                frameWidth.toFloat() / rendered.renderFrameWidth.toFloat()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (alpha shl 24) or (argb and 0x00FFFFFF)
}
