package com.example.gifconverter.processor

import com.example.gifconverter.Logger
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.VideoConverter
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * 落盘导出层（重构阶段2 自 MediaProcessor 迁出）：
 * 临时 GIF 校验与落盘，失败不覆盖已有好文件。
 */
object GifOutputCommitter {

    /**
     * C-S2：校验临时输出是否为非空的合法 GIF（前 6 字节为 GIF87a 或 GIF89a）。
     */
    fun isValidGifFile(file: File, logger: Logger): Boolean {
        if (!file.exists() || file.length() <= 0L) {
            return false
        }
        val header = ByteArray(6)
        var read = 0
        try {
            FileInputStream(file).use { input ->
                while (read < header.size) {
                    val n = input.read(header, read, header.size - read)
                    if (n < 0) break
                    read += n
                }
            }
        } catch (e: IOException) {
            logger.w("MediaProcessor", "读取输出文件头失败: ${e.message}", e)
            return false
        }
        if (read < header.size) {
            return false
        }
        val magic = String(header, Charsets.US_ASCII)
        return magic == "GIF87a" || magic == "GIF89a"
    }

    /**
     * C-S2：将已校验的临时文件落盘到最终位置（阶段2 安全复制）：
     * 同目录优先 rename；rename 失败时先复制到同目录暂存名、校验通过
     * 再 rename 到最终位置，复制/校验失败只删暂存，不碰已有好文件
     * （旧版直接 copy 覆盖最终文件，半截复制会毁掉原文件）。
     */
    fun commitTempOutput(tempFile: File, outputFile: File, logger: Logger) {
        if (tempFile.renameTo(outputFile)) {
            return
        }
        logger.w("MediaProcessor", "临时文件 rename 失败，改用暂存复制落盘: ${tempFile.name}")
        val expectedLength = tempFile.length()
        val parent = outputFile.parentFile
        val staging = if (parent != null) {
            File(parent, "${outputFile.name}.commit-${java.util.UUID.randomUUID()}.tmp")
        } else {
            File("${outputFile.name}.commit-${java.util.UUID.randomUUID()}.tmp")
        }
        try {
            tempFile.inputStream().use { input ->
                staging.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (staging.length() != expectedLength || !isValidGifFile(staging, logger)) {
                throw VideoConverter.ConversionException(
                    "GIF落盘失败，复制后校验不通过",
                    ConversionStage.GIF_GENERATION
                )
            }
            if (!staging.renameTo(outputFile)) {
                throw VideoConverter.ConversionException(
                    "GIF落盘失败，暂存文件无法移入最终位置",
                    ConversionStage.GIF_GENERATION
                )
            }
        } finally {
            if (staging.exists() && !staging.delete()) {
                logger.w("MediaProcessor", "删除落盘暂存文件失败: ${staging.name}")
            }
        }
        if (!tempFile.delete()) {
            logger.w("MediaProcessor", "删除临时输出文件失败: ${tempFile.name}")
        }
    }
}
