package com.example.gifconverter

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.example.gifconverter.converter.ConversionHolder
import com.example.gifconverter.estimator.formatSize
import java.io.File

// 阶段6下半自 MainActivity 迁出（扩展函数，只搬不改语义）：
// 选片入口、成功弹窗/分享/查看、旧文件清理。
internal fun MainActivity.selectVideo() {
    if (isConverting || ConversionHolder.isRunning) {
        showToast("正在转换中，请稍候...")
        return
    }
    // 通过系统文件选择器（SAF）选片，无需申请任何存储权限
    openVideoPicker()
}


internal fun MainActivity.showConversionSuccessDialog(
    gifUri: Uri,
    fileSize: Long,
    locationLabel: String = "",
    notice: String = ""
) {
    val builder = AlertDialog.Builder(this)
        .setTitle("转换成功")
        // 显示保存位置（阶段6 G30b）：相册/自定义目录/应用目录回退
        .setMessage(
            "文件大小: ${formatSize(fileSize)}" +
                if (locationLabel.isNotEmpty()) {
                    "\n保存位置: $locationLabel"
                } else {
                    "\n文件已保存"
                } +
                if (notice.isNotEmpty()) "\n提示: $notice" else ""
        )
        .setNegativeButton("完成", null)

    builder.setNeutralButton("查看") { _, _ -> openGif(gifUri) }
    // 导出已统一为 content://（MediaStore/SAF/FileProvider），恒提供分享；
    // 仅 FileProvider 覆盖不到的自定义目录回退 file:// 时不提供
    // （file:// 在 Android 7+ 跨应用分享会抛 FileUriExposedException）
    if (gifUri.scheme == "content") {
        builder.setPositiveButton("分享") { _, _ -> shareGif(gifUri) }
    }
    builder.show()
}

internal fun MainActivity.shareGif(gifUri: Uri) {
    try {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/gif"
            putExtra(Intent.EXTRA_STREAM, gifUri)
            // ClipData + 授权标志缺一不可：仅 EXTRA_STREAM 时
            // 部分接收方拿不到 content:// 读授权
            clipData = ClipData.newRawUri("GIF", gifUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "分享 GIF").apply {
            clipData = ClipData.newRawUri("GIF", gifUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(chooser)
    } catch (e: Exception) {
        logger.e("MainActivity", "分享 GIF 失败", e)
        showToast("分享失败: ${e.message}")
    }
}

internal fun MainActivity.openGif(gifUri: Uri) {
    try {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(gifUri, "image/gif")
            clipData = ClipData.newRawUri("GIF", gifUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(viewIntent)
    } catch (e: Exception) {
        logger.e("MainActivity", "打开 GIF 失败", e)
        showToast("没有可以查看该文件的应用")
    }
}

internal fun MainActivity.showToast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

internal fun MainActivity.openVideoPicker() {
    logger.i("MainActivity", "正在打开视频选择器...")
    
    val items = arrayOf("选择视频", "浏览文件")
    
    AlertDialog.Builder(this)
        .setTitle("选择视频来源")
        .setItems(items) { _, which ->
            when (which) {
                0 -> openMediaPicker()
                1 -> openDocumentPicker()
            }
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.openMediaPicker() {
    lastPickPersistable = false
    try {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "video/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        videoPickerLauncher.launch(Intent.createChooser(intent, "选择视频"))
        logger.i("MainActivity", "视频选择器已启动")
    } catch (e: Exception) {
        logger.e("MainActivity", "启动视频选择器失败", e)
        showToast("启动视频选择器失败: ${e.message}")
    }
}

internal fun MainActivity.openDocumentPicker() {
    lastPickPersistable = true
    try {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        videoPickerLauncher.launch(intent)
        logger.i("MainActivity", "文件选择器已启动")
    } catch (e: Exception) {
        logger.e("MainActivity", "启动文件选择器失败", e)
        showToast("启动文件选择器失败: ${e.message}")
    }
}

internal fun MainActivity.cleanupOldFiles() {
    deleteDirectory(filesDir.resolve("lid"))
    deleteDirectory(cacheDir.resolve("bin"))

    // 清理上次转换遗留的临时视频/GIF（超过一天）
    val expireTime = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    cacheDir.listFiles { file ->
        file.isFile && (file.name.startsWith("temp_video_") || file.name.startsWith("temp_gif_"))
    }?.forEach { file ->
        if (file.lastModified() < expireTime && file.delete()) {
            logger.i("MainActivity", "已清理临时文件: ${file.name}")
        }
    }
    
    // 清理旧的自定义FFmpeg文件（Android 14+ 不再支持自定义FFmpeg）
    filesDir.listFiles { _, name -> 
        name.startsWith("ffmpeg_custom_") 
    }?.forEach { file ->
        if (file.delete()) {
            logger.i("MainActivity", "已清理旧的自定义FFmpeg文件: ${file.absolutePath}")
        }
    }
}

internal fun MainActivity.deleteDirectory(dir: File) {
    if (dir.exists() && dir.isDirectory) {
        dir.deleteRecursively()
        logger.i("MainActivity", "已清理目录: ${dir.absolutePath}")
    }
}

