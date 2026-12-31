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
     * C-S2：将已校验的临时文件落盘到最终位置。
     * 同目录优先 rename（同一文件系统内完成，可覆盖已有文件）；
     * rename 失败时 copy + delete 兜底，复制后核对长度再删临时文件。
     */
    fun commitTempOutput(tempFile: File, outputFile: File, logger: Logger) {
        if (tempFile.renameTo(outputFile)) {
            return
        }
        logger.w("MediaProcessor", "临时文件 rename 失败，改用复制落盘: ${tempFile.name}")
        val expectedLength = tempFile.length()
        tempFile.inputStream().use { input ->
            outputFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (outputFile.length() != expectedLength || !isValidGifFile(outputFile, logger)) {
            throw VideoConverter.ConversionException(
                "GIF落盘失败，复制后校验不通过",
                ConversionStage.GIF_GENERATION
            )
        }
        if (!tempFile.delete()) {
            logger.w("MediaProcessor", "删除临时输出文件失败: ${tempFile.name}")
        }
    }
}
