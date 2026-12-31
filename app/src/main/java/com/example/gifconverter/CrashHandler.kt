package com.example.gifconverter

import android.content.Context
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 崩溃处理器：捕获未捕获异常，同步落盘崩溃日志后交回默认处理器。
 *
 * 阶段6 加固：
 * - [init] 幂等：重复 init 不再把自己设为默认处理器造成自递归；
 * - [uncaughtException] 防重入：处理中再抛异常直接交默认处理器；
 * - 崩溃日志改落 filesDir/crash_logs（与 Logger 同为内部存储，
 *   旧版外部目录日志不迁移、随卸载消失），不再明文暴露在外部目录；
 * - 日志统一走 [Logger]（异步队列在进程死亡前可能来不及刷盘，
 *   故崩溃文件仍同步直写为唯一可靠记录）。
 */
class CrashHandler private constructor() : Thread.UncaughtExceptionHandler {

    private var defaultHandler: Thread.UncaughtExceptionHandler? = null
    private lateinit var context: Context
    private val installed = AtomicBoolean(false)
    private val handling = AtomicBoolean(false)

    /** 初始化（幂等，重复调用无副作用）。 */
    @Synchronized
    fun init(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        this.context = context.applicationContext
        val current = Thread.getDefaultUncaughtExceptionHandler()
        // 当前默认处理器已是自己时绝不保存，避免自递归
        defaultHandler = if (current === this) null else current
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (!handling.compareAndSet(false, true)) {
            // 防重入：处理崩溃时再崩，直接交默认处理器，不再落盘
            delegate(thread, throwable)
            return
        }
        try {
            saveCrashLog(throwable)
            if (::context.isInitialized) {
                Logger.getInstance(context).e("CrashHandler", "App crashed", throwable)
            }
            System.err.println("App crashed: ${throwable.message}")
        } catch (e: Exception) {
            System.err.println("CrashHandler 处理崩溃失败: ${e.message}")
        } finally {
            delegate(thread, throwable)
        }
    }

    private fun delegate(thread: Thread, throwable: Throwable) {
        val handler = defaultHandler
        if (handler != null && handler !== this) {
            handler.uncaughtException(thread, throwable)
        }
    }

    private fun saveCrashLog(throwable: Throwable) {
        try {
            if (!::context.isInitialized) return
            val logDir = File(context.filesDir, "crash_logs")
            if (!logDir.exists() && !logDir.mkdirs()) {
                System.err.println("无法创建崩溃日志目录")
                return
            }
            val now = Date()
            val fileName =
                "crash_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)}.txt"
            val stackTrace = StringWriter().also { sw ->
                throwable.printStackTrace(PrintWriter(sw))
            }.toString()
            FileWriter(File(logDir, fileName)).use { writer ->
                writer.write(
                    "Crash Time: " +
                        "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)}\n"
                )
                writer.write(
                    "Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n"
                )
                writer.write("Android Version: ${android.os.Build.VERSION.RELEASE}\n")
                writer.write(
                    "App Version: " +
                        "${context.packageManager.getPackageInfo(context.packageName, 0).versionName}\n"
                )
                writer.write("\nStack Trace:\n")
                writer.write(stackTrace)
            }
        } catch (e: Exception) {
            System.err.println("Failed to save crash log: ${e.message}")
        }
    }

    companion object {
        @Volatile
        private var instance: CrashHandler? = null

        fun getInstance(): CrashHandler {
            return instance ?: synchronized(this) {
                instance ?: CrashHandler().also { instance = it }
            }
        }
    }
}
