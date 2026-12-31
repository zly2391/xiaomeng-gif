package com.example.gifconverter

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 日志管理器
 * 提供详细的日志记录功能
 */
class Logger private constructor(private val context: Context) {

    companion object {
        const val LOG_DIR = "logs"
        const val MAX_LOG_FILES = 7 // 保留最近7天的日志
        private const val MAX_LOG_SIZE_BYTES = 2L * 1024 * 1024 // 单日日志上限 2MB，超出后轮转一次
        private const val MAX_QUEUED_WRITES = 512 // 写队列上限，满时丢弃新日志并计数
        
        @Volatile
        private var instance: Logger? = null
        
        /**
         * 子进程 stderr 尾部诊断脱敏（纯函数，阶段6 G12）：失败时
         * 以 WARN 落盘供 release 诊断（旧版只记 DEBUG、release 被丢，
         * 失败无从排查），但先去掉绝对路径与 content:// URI 防隐私
         * 泄露，并截断到尾部 [maxChars] 字符。
         */
        fun sanitizeDiagnostic(text: String, maxChars: Int = 2000): String {
            val withoutUris = text.replace(
                Regex("content://\\S+"), "content://<uri>"
            )
            val withoutPaths = withoutUris.replace(
                Regex("(/[^\\s:'\"()\\[\\]]+)+"), "<path>"
            )
            return if (withoutPaths.length <= maxChars) {
                withoutPaths
            } else {
                "…" + withoutPaths.takeLast(maxChars)
            }
        }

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

    // 单线程串行写日志，避免多线程同时写同一文件导致内容错乱或丢失。
    // 队列有界（阶段6）：磁盘卡死/日志洪泛时不无限积压占内存，
    // 满时丢弃新条目并计数，下一次成功写入时在日志里注明丢弃数。
    private val droppedWrites = AtomicLong(0)
    private val writeExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_WRITES)
    ) { runnable -> Thread(runnable, "app-logger").apply { isDaemon = true } }.apply {
        rejectedExecutionHandler = java.util.concurrent.RejectedExecutionHandler { _, _ ->
            droppedWrites.incrementAndGet()
        }
    }

    // 轮转失败后本进程内停轮转（避免每条日志都重试 rename 刷错误）
    @Volatile
    private var rotationDisabled = false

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
    fun w(tag: String, message: String, e: Throwable? = null) {
        log("WARN", tag, message, e)
    }

    /**
     * 记录错误日志
     */
    fun e(tag: String, message: String, e: Throwable? = null) {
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
     * 清理旧日志文件（启动时调用）：按日期保留最近 [MAX_LOG_FILES] 天，
     * 当日文件与对应 .bak 一并计入同一天；更旧日期的 .txt 与 .bak
     * 一起删除（旧版只数 .txt，旧日 .bak 永久残留）。删除失败记
     * System.err，不静默。
     */
    fun cleanupOldLogs() {
        try {
            val files = logDir.listFiles()?.filter {
                it.name.startsWith("app_log_") &&
                    (it.name.endsWith(".txt") || it.name.endsWith(".txt.bak"))
            } ?: return
            fun dateOf(file: File): String =
                file.name.removePrefix("app_log_").removeSuffix(".bak")
                    .removeSuffix(".txt")
            val dates = files.map { dateOf(it) }.distinct().sorted()
            if (dates.size <= MAX_LOG_FILES) return
            val currentDate = fileDateFormat.get()?.format(Date()) ?: ""
            val expiredDates = dates.take(dates.size - MAX_LOG_FILES)
                .filter { it != currentDate }.toSet()
            files.filter { dateOf(it) in expiredDates }.forEach { file ->
                if (!file.delete()) {
                    System.err.println("清理旧日志失败: ${file.name}")
                }
            }
        } catch (e: Exception) {
            System.err.println("清理日志失败: ${e.message}")
        }
    }

    /**
     * 核心日志记录方法
     */
    private fun log(level: String, tag: String, message: String, e: Throwable?) {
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
                // 单日日志超过上限时轮转一次，避免无限增长占满存储；
                // delete/rename 返回值必须查（阶段6）：失败记 System.err
                // 并停轮转，避免每条日志重复失败刷屏
                if (!rotationDisabled && logFile.length() > MAX_LOG_SIZE_BYTES) {
                    val backup = File(logDir, logFile.name + ".bak")
                    val deleted = !backup.exists() || backup.delete()
                    if (!deleted || !logFile.renameTo(backup)) {
                        rotationDisabled = true
                        System.err.println(
                            "日志轮转失败（delete=$deleted），本进程停轮转: ${logFile.name}"
                        )
                    }
                }
                FileWriter(logFile, true).use { writer ->
                    val dropped = droppedWrites.getAndSet(0)
                    if (dropped > 0) {
                        writer.write("[Logger] 队列满丢弃 $dropped 条日志\n")
                    }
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