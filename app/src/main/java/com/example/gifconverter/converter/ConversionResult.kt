package com.example.gifconverter.converter

sealed class ConversionResult {
    data class Success(
        val outputPath: String,
        val fileSize: Long,
        val frameCount: Int,
        val durationMs: Long,
        // 用户可见提示（预算 WARN/zscale 回退抖动丢失等）
        val notices: List<String> = emptyList()
    ) : ConversionResult()

    data class Error(
        val message: String,
        val stage: ConversionStage,
        val cause: Throwable? = null
    ) : ConversionResult()

    data class Progress(
        val stage: ConversionStage,
        val progress: Float,
        val detail: String
    ) : ConversionResult()
}

enum class ConversionStage {
    VALIDATION,
    PREPARATION,
    FRAME_EXTRACTION,
    GIF_GENERATION,
    CLEANUP,
    COMPLETED
}
