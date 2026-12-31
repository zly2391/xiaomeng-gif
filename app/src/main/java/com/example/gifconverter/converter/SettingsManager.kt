package com.example.gifconverter.converter

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.example.gifconverter.Logger
import com.example.gifconverter.config.AppConfig
import java.io.File

class SettingsManager(appContext: Context) {

    // 只持有 applicationContext，避免长生命周期持有 Activity 造成泄漏
    private val context: Context = appContext.applicationContext
    private val logger: Logger = Logger.getInstance(this.context)

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    /**
     * 安全读字符串（阶段4）：从 getAll 快照转型，异类型旧值回退 null，
     * 不走裸 getString 抛 ClassCastException。
     */
    private fun safeString(key: String): String? = prefs.all[key] as? String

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
        // NaN/Infinity 或顺序颠倒的裁剪不落盘，避免之后拼出非法 crop 滤镜
        val values = listOf(left, top, right, bottom)
        if (values.any { !it.isFinite() } || right <= left || bottom <= top) {
            logger.w("SettingsManager", "忽略无效的待生效裁剪区域")
            return
        }
        val clamped = values.map { it.coerceIn(0f, 1f) }
        prefs.edit()
            .putString(KEY_PENDING_CROP_URI, videoUri)
            .putString(
                KEY_PENDING_CROP_RECT,
                "${clamped[0]},${clamped[1]},${clamped[2]},${clamped[3]}"
            )
            .apply()
    }

    /**
     * 读取指定视频的待生效裁剪区域；没有或不是同一视频时返回 null
     */
    fun getPendingCrop(videoUri: String): FloatArray? {
        if (safeString(KEY_PENDING_CROP_URI) != videoUri) return null
        val rect = safeString(KEY_PENDING_CROP_RECT) ?: return null
        val parts = rect.split(",")
        if (parts.size != 4) return null
        val values = parts.map { it.toFloatOrNull() ?: return null }
        // "NaN"/"Infinity" 能被 toFloatOrNull 解析，必须显式清洗
        if (values.any { !it.isFinite() }) return null
        val clamped = values.map { it.coerceIn(0f, 1f) }
        if (clamped[2] <= clamped[0] || clamped[3] <= clamped[1]) return null
        return clamped.toFloatArray()
    }

    fun clearPendingCrop() {
        prefs.edit()
            .remove(KEY_PENDING_CROP_URI)
            .remove(KEY_PENDING_CROP_RECT)
            .apply()
    }

    /**
     * 获取用户通过系统目录选择器授权的树 URI。
     * 同时检查持久化写授权是否仍在：授权被系统回收/用户撤销时明确记日志，
     * 写入方据此报错提示重新选择，而不是静默改写到其他目录。
     * 仍返回 URI 本身，因为同进程内的临时授权可能依然可用，写入时会再验证。
     */
    fun getExportTreeUri(): Uri? {
        val value = safeString(KEY_EXPORT_TREE_URI)
        if (value.isNullOrEmpty()) return null
        val uri = Uri.parse(value)
        if (!hasPersistedWritePermission(uri)) {
            logger.w(
                "SettingsManager",
                "自定义导出目录的持久化写授权不存在，重启后可能无法写入，请在设置中重新选择导出目录"
            )
        }
        return uri
    }

    /** 自定义导出目录的持久化写授权是否仍有效（供写入前检查）。 */
    fun hasPersistedExportPermission(): Boolean {
        val value = safeString(KEY_EXPORT_TREE_URI)
        if (value.isNullOrEmpty()) return false
        return hasPersistedWritePermission(Uri.parse(value))
    }

    private fun hasPersistedWritePermission(uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isWritePermission
            }
        }.getOrDefault(false)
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
        return safeString(KEY_EXPORT_PATH) ?: ""
    }

    /**
     * 获取文件系统形式的导出路径。
     *
     * 用户通过 SAF 选择的目录存的是 content:// 树 URI，必须经
     * [getExportTreeUri] + DocumentsContract 写入；这里绝不静默改写到
     * 应用私有目录（不进相册、卸载即删，用户却以为保存在所选目录），
     * 而是明确抛错，由调用方提示用户重新选择导出目录。
     *
     * @throws IllegalStateException 自定义导出路径为 content:// 时
     */
    fun getExportPath(): String {
        val exportPath = safeString(KEY_EXPORT_PATH)
        if (!exportPath.isNullOrEmpty()) {
            if (exportPath.startsWith("content://")) {
                logger.e(
                    "SettingsManager",
                    "自定义导出目录为 SAF 目录但缺少可用的目录授权，拒绝静默改写到应用私有目录"
                )
                throw IllegalStateException(
                    "自定义导出目录授权已失效，请在设置中重新选择导出目录"
                )
            }
            ensureWritableDir(File(exportPath))
            return exportPath
        }

        val defaultPath = defaultExportDir().absolutePath
        ensureWritableDir(File(defaultPath))
        return defaultPath
    }

    /** 默认导出目录（应用外部目录）。 */
    private fun defaultExportDir(): File =
        context.getExternalFilesDir("exports") ?: context.filesDir

    /** 确保目录存在且可写；不可写时明确记日志（调用方写入时会得到失败结果）。 */
    private fun ensureWritableDir(dir: File) {
        if (!dir.exists() && !dir.mkdirs()) {
            logger.e("SettingsManager", "无法创建导出目录: ${dir.name}")
            return
        }
        if (!dir.isDirectory || !dir.canWrite()) {
            logger.e("SettingsManager", "导出目录不是可写目录: ${dir.name}")
        }
    }

    /**
     * 检查是否设置了自定义导出路径。
     * content:// 形式也算自定义：即使树授权丢失，也应明确报错提示重选，
     * 而不是当作没设置、静默改存相册/私有目录。
     */
    fun hasCustomExportPath(): Boolean {
        if (getExportTreeUri() != null) return true
        val exportPath = safeString(KEY_EXPORT_PATH)
        return !exportPath.isNullOrEmpty()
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
     * 保存应用配置：commit 同步落盘并返回结果，调用方据此报成功/失败，
     * 不再 apply 异步却报「已保存」（阶段4）。
     */
    fun saveAppConfig(config: AppConfig): Boolean {
        val editor = prefs.edit()
        config.toPrefs(editor)
        return editor.commit()
    }

    /**
     * 保存应用配置与导出目录选择（同一 editor 一次 commit，口径统一为
     * 待保存：设置页改导出目录后点保存才落盘）。[exportTreeUri] 为 null
     * 表示使用默认导出路径。
     */
    fun saveSettingsAndExport(
        config: AppConfig,
        exportTreeUri: Uri?,
        exportDisplayPath: String
    ): Boolean {
        val editor = prefs.edit()
        config.toPrefs(editor)
        editor.putString(KEY_EXPORT_TREE_URI, exportTreeUri?.toString() ?: "")
        editor.putString(KEY_EXPORT_PATH, exportDisplayPath)
        return editor.commit()
    }

    /**
     * 重置为默认配置：只删 AppConfig 参数键，保留导出目录选择与 SAF
     * 授权（旧版 editor.clear() 会把导出树 URI 一并清掉、授权成孤儿）。
     * commit 同步落盘并返回结果。
     */
    fun resetToDefaults(): Boolean {
        val editor = prefs.edit()
        AppConfig.removeFromPrefs(editor)
        return editor.commit()
    }

    /**
     * 验证导出路径：目录必须存在（或可创建）、是目录且可写。
     * 自定义 SAF 目录则验证树 URI 与持久化写授权。
     */
    fun validateExportPath(): Boolean = validateExportSelection(
        getExportTreeUri(), hasCustomExportPath(), getExportDisplayPath()
    )

    /**
     * 验证一份（可能尚未落盘的）导出目录选择：未启用自定义目录时验证
     * 默认导出目录可写；启用时必须已选目录且持久化写授权仍在。
     * 设置页保存前真正调用（阶段4，此前 validateExportPath 零调用）。
     */
    fun validateExportSelection(
        treeUri: Uri?,
        customEnabled: Boolean,
        displayPath: String = ""
    ): Boolean {
        if (!customEnabled) {
            val dir = defaultExportDir()
            return if (!dir.exists() && !dir.mkdirs()) {
                false
            } else {
                dir.isDirectory && dir.canWrite()
            }
        }
        if (treeUri != null) return hasPersistedWritePermission(treeUri)
        // 旧版文件路径形式的自定义目录（无 SAF 树 URI）：目录可写即有效
        if (displayPath.isNotEmpty() && !displayPath.startsWith("content://")) {
            val dir = File(displayPath)
            return if (!dir.exists() && !dir.mkdirs()) {
                false
            } else {
                dir.isDirectory && dir.canWrite()
            }
        }
        return false
    }
}