package com.example.gifconverter

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 日志管理器
 * 提供详细的日志记录功能
 */
class Logger private constructor(private val context: Context) {

    companion object {
        const val LOG_DIR = "logs"
        const val MAX_LOG_FILES = 7 // 保留最近7天的日志
        private const val MAX_LOG_SIZE_BYTES = 2L * 1024 * 1024 // 单日日志上限 2MB，超出后轮转一次
        
        @Volatile
        private var instance: Logger? = null
        
        fun getInstance(context: Context): Logger {
            return instance ?: synchronized(this) {
                instance ?: Logger(context.applicationContext).also { instance = it }
            }
        }
    }

    // 是否为 debuggable 构建。项目未开启 buildFeatures.buildConfig，
    // BuildConfig 类不会生成，故用 ApplicationInfo 标志判断 debug/release。
    private val isDebugBuild: Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    // 日志目录放在应用内部存储（filesDir），不落外部目录：
    // 外部目录可被其他应用/文件管理器直接读取，日志含路径等隐私信息不应明文暴露。
    // 注：旧版本写在外部目录的日志不会迁移，将随卸载或手动清理消失。
    private val logDir: File by lazy {
        val dir = File(context.filesDir, LOG_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        dir
    }

    private val dateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat {
            return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        }
    }
    
    private val fileDateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat {
            return SimpleDateFormat("yyyyMMdd", Locale.US)
        }
    }

    // 单线程串行写日志，避免多线程同时写同一文件导致内容错乱或丢失
    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "app-logger").apply { isDaemon = true }
    }

    /**
     * 记录信息日志
     */
    fun i(tag: String, message: String) {
        log("INFO", tag, message, null)
    }

    /**
     * 记录调试日志
     */
    fun d(tag: String, message: String) {
        log("DEBUG", tag, message, null)
    }

    /**
     * 记录警告日志
     */
    fun w(tag: String, message: String, e: Exception? = null) {
        log("WARN", tag, message, e)
    }

    /**
     * 记录错误日志
     */
    fun e(tag: String, message: String, e: Exception? = null) {
        log("ERROR", tag, message, e)
    }

    /**
     * 记录转换进度
     */
    fun progress(step: String, detail: String = "") {
        val msg = if (detail.isNotEmpty()) "$step - $detail" else step
        log("PROGRESS", "Conversion", msg, null)
    }

    /**
     * 记录 FFmpeg 输出
     */
    fun ffmpegOutput(output: String) {
        log("FFMPEG", "Output", output, null)
    }

    /**
     * 记录 Gifski 输出
     */
    fun gifskiOutput(output: String) {
        log("GIFSKI", "Output", output, null)
    }

    /**
     * 获取当前日志文件路径
     */
    fun getCurrentLogFile(): String {
        return try {
            File(logDir, "app_log_${fileDateFormat.get()?.format(Date())}.txt").absolutePath
        } catch (e: Exception) {
            "日志文件路径获取失败: ${e.message}"
        }
    }

    /**
     * 获取所有日志文件列表
     */
    fun getLogFiles(): List<File> {
        return try {
            logDir.listFiles()?.filter { it.name.endsWith(".txt") }?.sortedBy { it.name } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 清理旧日志文件
     * 注意：只在应用启动时调用，避免频繁清理
     */
    fun cleanupOldLogs() {
        try {
            val files = getLogFiles()
            if (files.size > MAX_LOG_FILES) {
                // 只删除最旧的文件，保留最近7天的
                val currentDate = fileDateFormat.get()?.format(Date()) ?: ""
                files.take(files.size - MAX_LOG_FILES).forEach { 
                    if (!it.name.contains(currentDate)) {
                        it.delete()
                    }
                }
            }
        } catch (e: Exception) {
            // 清理日志失败，记录错误
            System.err.println("清理日志失败: ${e.message}")
        }
    }

    /**
     * 读取日志内容
     */
    fun readLogContent(): String {
        return try {
            val logFile = File(getCurrentLogFile())
            if (logFile.exists() && logFile.canRead()) {
                logFile.readText()
            } else {
                "日志文件不存在或无法读取"
            }
        } catch (e: Exception) {
            "无法读取日志: ${e.message}"
        }
    }

    /**
     * 清除所有日志
     */
    fun clearAllLogs() {
        // 放到写线程执行，保证已排队的日志先写完
        writeExecutor.execute {
            try {
                logDir.listFiles()?.forEach {
                    try {
                        it.delete()
                    } catch (e: Exception) {
                        // 单个文件删除失败，继续删除其他文件
                    }
                }
            } catch (e: Exception) {
                // 清除日志失败，记录错误
                System.err.println("清除日志失败: ${e.message}")
            }
        }
    }

    /**
     * 核心日志记录方法
     */
    private fun log(level: String, tag: String, message: String, e: Exception?) {
        // release 构建只落盘 WARN/ERROR：INFO/DEBUG/PROGRESS 及 FFmpeg/Gifski
        // 原始输出常含完整命令、全路径与容器元数据，分享日志即泄露隐私。
        if (!isDebugBuild && level != "WARN" && level != "ERROR") {
            return
        }
        val timestamp = dateFormat.get()?.format(Date()) ?: ""
        val logMessage = buildString {
            append("[$timestamp] ")
            append("[$level] ")
            append("[$tag] ")
            append(message)
            e?.let {
                append("\n  Exception: ${it.message}")
                it.stackTrace.take(5).forEach { element ->
                    append("\n    at $element")
                }
            }
            append("\n")
        }

        // 异步写入文件，避免在主线程做磁盘 IO
        writeExecutor.execute {
            try {
                if (!logDir.exists()) {
                    logDir.mkdirs()
                }
                val logFile = File(logDir, "app_log_${fileDateFormat.get()?.format(Date())}.txt")
                // 单日日志超过上限时轮转一次，避免无限增长占满存储
                if (logFile.length() > MAX_LOG_SIZE_BYTES) {
                    val backup = File(logDir, logFile.name + ".bak")
                    backup.delete()
                    logFile.renameTo(backup)
                }
                FileWriter(logFile, true).use { writer ->
                    writer.write(logMessage)
                }
            } catch (e: Exception) {
                System.err.println("日志写入失败: ${e.message}")
            }
        }

        // 只将错误日志输出到控制台，其他日志仅写入文件
        if (level == "ERROR") {
            System.err.println(logMessage)
        }
    }
}