package com.example.gifconverter.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.gifconverter.Logger
import com.example.gifconverter.converter.SettingsManager
import java.io.File

// 阶段6下半自 MainActivity 迁出（只搬不改语义）：导出落盘顶层函数。
/**
 * 导出 GIF（顶层函数，转换持有者在 IO 线程调用，不持有 Activity）：
 * - 设置了自定义目录时只写该目录，失败明确报错返回 null，
 *   不静默改存相册/应用私有目录（用户以为保存在所选目录）；
 * - 未设置时 Android 10+ 写 MediaStore 相册（Pictures/小萌GIF），
 *   Android 9 及以下写公共 Pictures/小萌GIF 并触发媒体扫描，
 *   公共目录不可写（如未授予存储权限）时明确记日志后回退应用外部目录。
 * @return 导出成功的 Uri，失败返回 null
 */
internal fun exportGifToDestination(
    context: Context,
    settingsManager: SettingsManager,
    logger: Logger,
    sourceFile: File,
    displayName: String
): Uri? {
    if (!sourceFile.exists() || sourceFile.length() == 0L) {
        logger.e("MainActivity", "待导出的 GIF 文件无效")
        return null
    }
    if (settingsManager.hasCustomExportPath()) {
        val treeUri = settingsManager.getExportTreeUri()
        val saved = when {
            treeUri != null -> writeGifToTreeUri(context, settingsManager, logger, sourceFile, treeUri, displayName)
            settingsManager.getExportDisplayPath().startsWith("content://") -> {
                // 只剩 content:// 展示路径、树授权已丢失：明确报错提示重选，
                // 绝不静默改写到应用私有目录
                logger.e(
                    "MainActivity",
                    "自定义导出目录授权已失效，请在设置中重新选择导出目录"
                )
                null
            }
            else -> try {
                writeGifToDirectory(
                    context, logger, sourceFile,
                    File(settingsManager.getExportPath()), displayName
                )
            } catch (e: IllegalStateException) {
                logger.e("MainActivity", "自定义导出目录不可用: ${e.message}", e)
                null
            }
        }
        if (saved == null) {
            logger.e("MainActivity", "保存到自定义导出目录失败，未改存其他位置")
        }
        return saved
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val saved = saveGifToMediaStore(context, logger, sourceFile, displayName)
        if (saved != null) {
            return saved
        }
        logger.e("MainActivity", "保存到系统相册失败，回退应用外部目录")
    } else {
        // Android 9 及以下：RELATIVE_PATH 不可用，写公共 Pictures/小萌GIF
        // 并由 writeGifToDirectory 触发媒体扫描进相册；
        // 需要 WRITE_EXTERNAL_STORAGE（maxSdkVersion=28，转换前已请求）
        @Suppress("DEPRECATION")
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "小萌GIF"
        )
        val saved = writeGifToDirectory(context, logger, sourceFile, publicDir, displayName)
        if (saved != null) {
            return saved
        }
        logger.e(
            "MainActivity",
            "保存到公共 Pictures/小萌GIF 失败（可能未授予存储权限），回退应用外部目录"
        )
    }
    return writeGifToDirectory(
        context, logger, sourceFile,
        context.getExternalFilesDir("exports") ?: context.filesDir, displayName
    )
}

/**
 * 通过 SAF 目录授权写入 GIF：Android 10+ 分区存储下唯一可靠的用户目录写入口。
 * createDocument 需要文档 URI，须先由树 URI 构建，不能直接传树 URI。
 */
private fun writeGifToTreeUri(
    context: Context,
    settingsManager: SettingsManager,
    logger: Logger,
    sourceFile: File,
    treeUri: Uri,
    displayName: String
): Uri? {
    return try {
        if (!settingsManager.hasPersistedExportPermission()) {
            // 持久化授权不在时同进程临时授权可能仍可用，继续尝试写入，
            // 失败会在下方明确报错，而不是静默换目录
            logger.w("MainActivity", "自定义导出目录无持久化写授权，尝试以当前授权写入")
        }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, DocumentsContract.getTreeDocumentId(treeUri)
        )
        val docUri = DocumentsContract.createDocument(
            context.contentResolver, parentDocUri, "image/gif", displayName
        ) ?: return null
        context.contentResolver.openOutputStream(docUri)?.use { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        } ?: return null
        logger.i("MainActivity", "GIF 已保存到自定义目录")
        docUri
    } catch (e: Exception) {
        logger.e("MainActivity", "写入自定义目录失败，请在设置中重新选择导出目录", e)
        null
    }
}

private fun writeGifToDirectory(
    context: Context,
    logger: Logger,
    sourceFile: File,
    dir: File,
    displayName: String
): Uri? {
    return try {
        if (!dir.exists() && !dir.mkdirs()) {
            logger.e("MainActivity", "无法创建导出目录: ${dir.name}")
            return null
        }
        if (!dir.isDirectory || !dir.canWrite()) {
            logger.e("MainActivity", "导出目录不可写: ${dir.name}")
            return null
        }
        val target = File(dir, displayName)
        sourceFile.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/gif"), null)
        logger.i("MainActivity", "GIF 已保存: ${target.name}")
        // 对外一律给 FileProvider content://（authority 与 Manifest
        // ${applicationId}.fileprovider 对应，运行时 packageName 即 applicationId），
        // 避免 file:// 跨应用打开/分享抛 FileUriExposedException；
        // 自定义目录不在 file_paths 覆盖范围时回退 file:// 并明确记日志
        try {
            FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", target
            )
        } catch (e: Exception) {
            logger.w(
                "MainActivity",
                "FileProvider 无法覆盖导出路径，回退 file Uri: ${target.name}", e
            )
            Uri.fromFile(target)
        }
    } catch (e: Exception) {
        logger.e("MainActivity", "写入目录失败: ${dir.name}", e)
        null
    }
}

private fun saveGifToMediaStore(
    context: Context,
    logger: Logger,
    sourceFile: File,
    displayName: String
): Uri? {
    return try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/小萌GIF")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = context.contentResolver.insert(collection, values) ?: return null
        context.contentResolver.openOutputStream(itemUri)?.use { output ->
            sourceFile.inputStream().use { it.copyTo(output) }
        } ?: return null
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        context.contentResolver.update(itemUri, values, null, null)
        logger.i("MainActivity", "GIF 已保存到相册: $itemUri")
        itemUri
    } catch (e: Exception) {
        logger.e("MainActivity", "保存到相册失败", e)
        null
    }
}

