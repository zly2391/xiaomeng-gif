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

    init {
        // 清理旧版 pendingCrop 残留（只删这两个旧键，不动其他设置）
        if (prefs.contains(LEGACY_KEY_PENDING_CROP_URI) ||
            prefs.contains(LEGACY_KEY_PENDING_CROP_RECT)
        ) {
            prefs.edit()
                .remove(LEGACY_KEY_PENDING_CROP_URI)
                .remove(LEGACY_KEY_PENDING_CROP_RECT)
                .apply()
        }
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
        // 旧版 pendingCrop 残留键（阶段6 整套删除）：仅用于启动时清理旧值，
        // 裁剪只认编辑页确认回传，不再有旁路持久化
        private const val LEGACY_KEY_PENDING_CROP_URI = "pending_crop_uri"
        private const val LEGACY_KEY_PENDING_CROP_RECT = "pending_crop_rect"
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

    // persistedUriPermissions 是 IPC，主线程 loadSettings 链会多次查
    // 同一 Uri（阶段6 G40）：2 秒 TTL 缓存，保存导出选择时失效；
    // 写入前检查仍走同一函数，TTL 内外部撤销最多延迟 2 秒感知，
    // 实际写入失败仍会明确报错，不静默换目录。
    @Volatile
    private var permissionCacheUri: String? = null
    @Volatile
    private var permissionCacheValue = false
    @Volatile
    private var permissionCacheAtMs = 0L

    private fun hasPersistedWritePermission(uri: Uri): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (permissionCacheUri == uri.toString() &&
            now - permissionCacheAtMs < 2_000L
        ) {
            return permissionCacheValue
        }
        val value = runCatching {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isWritePermission
            }
        }.getOrDefault(false)
        permissionCacheUri = uri.toString()
        permissionCacheValue = value
        permissionCacheAtMs = now
        return value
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
     * 获取应用配置
     */
    fun getAppConfig(): AppConfig {
        return AppConfig.fromPrefs(prefs)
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
        permissionCacheUri = null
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
     * 验证一份（可能尚未落盘的）导出目录选择：未启用自定义目录时验证
     * 默认导出目录可写；启用时必须已选目录且持久化写授权仍在。
     * 设置页保存前真正调用（阶段4 起；旧 validateExportPath 包装零调用已删）。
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