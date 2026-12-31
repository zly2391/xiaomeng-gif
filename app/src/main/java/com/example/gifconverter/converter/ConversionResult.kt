package com.example.gifconverter.converter

sealed class ConversionResult {
    data class Success(
        val outputPath: String,
        val fileSize: Long,
        val frameCount: Int,
        val durationMs: Long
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
