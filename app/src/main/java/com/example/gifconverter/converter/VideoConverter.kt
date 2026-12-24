package com.example.gifconverter.converter

import android.content.Context
import com.example.gifconverter.BinaryManager
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import com.example.gifconverter.editor.TimeRange
import com.example.gifconverter.processor.MediaProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.IOException

class VideoConverter(private val context: Context) {

    private val logger = Logger.getInstance(context)
    private val binaryManager = BinaryManager(context)
    private val mediaProcessor = MediaProcessor(context, binaryManager, logger)

    init {
        cleanupOldTempDirs()
    }

    /**
     * 取消当前正在执行的转换
     */
    fun cancelConversion() {
        mediaProcessor.cancelConversion()
    }

    fun convert(
        inputPath: String,
        outputPath: String,
        startTime: Int,
        duration: Int,
        ffmpegConfig: AppConfig.FFmpegConfig,
        gifskiConfig: AppConfig.GifskiConfig,
        segments: List<TimeRange> = emptyList(),
        onProgress: ((Float) -> Unit)? = null
    ): Flow<ConversionResult> = flow {
        val conversionId = System.currentTimeMillis()
        val tempDir = File(context.cacheDir, "conversion_$conversionId").apply { mkdirs() }

        try {
            emit(ConversionResult.Progress(ConversionStage.VALIDATION, 0f, "验证输入参数"))
            validateInput(inputPath, startTime, duration)

            emit(ConversionResult.Progress(ConversionStage.PREPARATION, 0.1f, "准备转换环境"))
            ensureOutputDirectory(outputPath)

            val actualStartTime = startTime
            val actualDuration = duration
            
            logConversionInfo(inputPath, outputPath, actualStartTime, actualDuration, ffmpegConfig)
            
            // 使用管道化 FFmpeg + Gifski 转换
            emit(ConversionResult.Progress(ConversionStage.GIF_GENERATION, 0.2f, "正在使用管道化 FFmpeg + Gifski 转换"))
            logger.i("VideoConverter", "开始管道化转换")
            try {
                mediaProcessor.convertWithPipe(
                    inputPath = inputPath,
                    outputPath = outputPath,
                    startTime = actualStartTime,
                    duration = actualDuration,
                    ffmpegConfig = ffmpegConfig,
                    gifskiConfig = gifskiConfig,
                    segments = segments,
                    onProgress = onProgress
                )
                logger.i("VideoConverter", "管道化转换成功")
            } catch (e: Exception) {
                logger.e("VideoConverter", "管道化转换失败: ${e.message}", e)
                throw e
            }
            
            emit(ConversionResult.Progress(ConversionStage.GIF_GENERATION, 0.9f, "GIF生成完成"))

            emit(ConversionResult.Progress(ConversionStage.CLEANUP, 0.9f, "清理临时文件"))

            val outputFile = File(outputPath)
            emit(ConversionResult.Success(
                outputPath = outputPath,
                fileSize = outputFile.length(),
                frameCount = -1, // 不适用
                duration = duration
            ))

        } catch (e: CancellationException) {
            // 用户取消：向上抛出，不要当作普通错误处理
            throw e
        } catch (e: ConversionException) {
            logger.e("VideoConverter", "转换失败: ${e.stage}", e)
            emit(ConversionResult.Error(e.message ?: "转换失败", e.stage, e))
        } catch (e: Exception) {
            logger.e("VideoConverter", "转换失败", e)
            emit(ConversionResult.Error(e.message ?: "未知错误", ConversionStage.VALIDATION, e))
        } finally {
            cleanup(tempDir)
        }
    }.flowOn(Dispatchers.IO)

    private fun cleanupOldTempDirs() {
        val cacheDir = context.cacheDir
        val thresholdTime = System.currentTimeMillis() - 24 * 60 * 60 * 1000

        cacheDir.listFiles { file ->
            file.isDirectory && file.name.startsWith("conversion_")
        }?.forEach { dir ->
            if (dir.lastModified() < thresholdTime) {
                try {
                    dir.deleteRecursively()
                    logger.i("VideoConverter", "清理过期临时目录: ${dir.name}")
                } catch (e: Exception) {
                    logger.w("VideoConverter", "清理临时目录失败: ${dir.name}", e)
                }
            }
        }
    }

    private fun validateInput(inputPath: String, startTime: Int, duration: Int) {
        val videoFile = File(inputPath)
        if (!videoFile.exists() || !videoFile.isFile) {
            throw ConversionException("视频文件不存在: $inputPath", ConversionStage.VALIDATION)
        }

        if (startTime < 0) {
            throw ConversionException("开始时间不能为负数", ConversionStage.VALIDATION)
        }

        if (duration <= 0) {
            throw ConversionException("持续时间必须大于0", ConversionStage.VALIDATION)
        }
    }

    private fun ensureOutputDirectory(outputPath: String) {
        File(outputPath).parentFile?.let { dir ->
            if (!dir.exists() && !dir.mkdirs()) {
                throw ConversionException("无法创建输出目录: ${dir.absolutePath}", ConversionStage.PREPARATION)
            }
        }
    }

    private fun logConversionInfo(
        inputPath: String,
        outputPath: String,
        startTime: Int,
        duration: Int,
        config: AppConfig.FFmpegConfig
    ) {
        logger.i("VideoConverter", "开始生成 GIF:")
        logger.i("VideoConverter", "  输入路径: $inputPath")
        logger.i("VideoConverter", "  输出路径: $outputPath")
        logger.i("VideoConverter", "  开始时间: $startTime")
        logger.i("VideoConverter", "  持续时间: $duration")
        logger.i("VideoConverter", "  FPS: ${config.fps}")
        logger.i("VideoConverter", "  分辨率: ${config.resolution}")
        logger.i("VideoConverter", "  宽高比: ${config.aspectRatio.description}")
    }

    private fun cleanup(dir: File) {
        if (!dir.exists()) return

        try {
            dir.deleteRecursively()
            logger.i("VideoConverter", "清理临时目录成功: ${dir.absolutePath}")
        } catch (e: IOException) {
            logger.w("VideoConverter", "清理临时目录失败: ${dir.absolutePath}", e)
        }
    }

    class ConversionException(message: String, val stage: ConversionStage) : Exception(message)
}
