package com.example.gifconverter.converter

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.example.gifconverter.config.AppConfig
import java.io.File

class SettingsManager(private val context: Context) {

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    companion object {
        private const val KEY_EXPORT_PATH = "export_path"
        // SAF 授权目录（Android 10+ 分区存储下只有它能真正写入用户选择的目录）
        private const val KEY_EXPORT_TREE_URI = "export_tree_uri"
        // 待生效的裁剪区域（归一化 0-1），只在裁剪时写入，换视频时清除
        private const val KEY_PENDING_CROP_URI = "pending_crop_uri"
        private const val KEY_PENDING_CROP_RECT = "pending_crop_rect"
    }

    /**
     * 保存待生效的裁剪区域（归一化坐标）
     */
    fun savePendingCrop(videoUri: String, left: Float, top: Float, right: Float, bottom: Float) {
        prefs.edit()
            .putString(KEY_PENDING_CROP_URI, videoUri)
            .putString(KEY_PENDING_CROP_RECT, "$left,$top,$right,$bottom")
            .apply()
    }

    /**
     * 读取指定视频的待生效裁剪区域；没有或不是同一视频时返回 null
     */
    fun getPendingCrop(videoUri: String): FloatArray? {
        if (prefs.getString(KEY_PENDING_CROP_URI, null) != videoUri) return null
        val rect = prefs.getString(KEY_PENDING_CROP_RECT, null) ?: return null
        val parts = rect.split(",")
        if (parts.size != 4) return null
        val values = parts.map { it.toFloatOrNull() ?: return null }
        if (values[2] <= values[0] || values[3] <= values[1]) return null
        return values.toFloatArray()
    }

    fun clearPendingCrop() {
        prefs.edit()
            .remove(KEY_PENDING_CROP_URI)
            .remove(KEY_PENDING_CROP_RECT)
            .apply()
    }

    /**
     * 获取用户通过系统目录选择器授权的树 URI
     */
    fun getExportTreeUri(): Uri? {
        val value = prefs.getString(KEY_EXPORT_TREE_URI, null)
        return if (value.isNullOrEmpty()) null else Uri.parse(value)
    }

    /**
     * 保存/清除 SAF 目录授权
     */
    fun setExportTreeUri(uri: Uri?) {
        prefs.edit().putString(KEY_EXPORT_TREE_URI, uri?.toString() ?: "").apply()
    }

    /**
     * 获取用于界面展示的导出目录（可能是 content:// 或文件路径）
     */
    fun getExportDisplayPath(): String {
        return prefs.getString(KEY_EXPORT_PATH, null) ?: ""
    }

    /**
     * 获取导出路径
     */
    fun getExportPath(): String {
        val exportPath = prefs.getString(KEY_EXPORT_PATH, null)
        if (exportPath != null && exportPath.isNotEmpty()) {
            // 检查路径是否存在
            val path = if (exportPath.startsWith("content://")) {
                // 如果是content URI，使用应用内部存储作为备选
                context.getExternalFilesDir("exports")?.absolutePath ?: context.filesDir.absolutePath
            } else {
                exportPath
            }
            
            val dir = File(path)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            return path
        }
        
        // 默认导出路径
        val defaultPath = context.getExternalFilesDir("exports")?.absolutePath ?: context.filesDir.absolutePath
        val dir = File(defaultPath)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return defaultPath
    }
    
    /**
     * 检查是否设置了自定义导出路径
     */
    fun hasCustomExportPath(): Boolean {
        if (getExportTreeUri() != null) return true
        val exportPath = prefs.getString(KEY_EXPORT_PATH, null)
        return exportPath != null && exportPath.isNotEmpty() && !exportPath.startsWith("content://")
    }

    /**
     * 设置导出路径
     */
    fun setExportPath(path: String) {
        prefs.edit().putString(KEY_EXPORT_PATH, path).apply()
    }

    /**
     * 获取应用配置
     */
    fun getAppConfig(): AppConfig {
        return AppConfig.fromPrefs(prefs)
    }

    /**
     * 保存应用配置
     */
    fun saveAppConfig(config: AppConfig) {
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.apply()
    }

    /**
     * 重置为默认配置
     */
    fun resetToDefaults() {
        val editor = prefs.edit()
        editor.clear()
        editor.apply()
    }

    /**
     * 验证导出路径
     */
    fun validateExportPath(): Boolean {
        val path = getExportPath()
        val dir = File(path)
        return dir.exists() || dir.mkdirs()
    }
}