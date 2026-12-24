package com.example.gifconverter

import android.content.Context
import android.util.Log
import android.app.Application
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃处理器
 * 捕获应用崩溃并保存崩溃日志
 */
class CrashHandler private constructor() : Thread.UncaughtExceptionHandler {
    // 默认异常处理器
    private var defaultHandler: Thread.UncaughtExceptionHandler? = null
    // 上下文
    private lateinit var context: Context

    /**
     * 初始化崩溃处理器
     */
    fun init(context: Context) {
        this.context = context.applicationContext
        defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    /**
     * 处理未捕获的异常
     */
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        // 保存崩溃日志
        saveCrashLog(throwable)

        // 打印到控制台
        Log.e("CrashHandler", "App crashed", throwable)
        throwable.printStackTrace()

        // 调用默认处理器
        defaultHandler?.uncaughtException(thread, throwable)
    }

    /**
     * 保存崩溃日志
     */
    private fun saveCrashLog(throwable: Throwable) {
        try {
            // 创建崩溃日志目录
            val logDir = File(context.getExternalFilesDir(null), "crash_logs")
            logDir.mkdirs()

            // 创建日志文件
            val fileName = "crash_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
            val logFile = File(logDir, fileName)

            // 写入崩溃信息
            FileWriter(logFile).use { writer ->
                writer.write("Crash Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}\n")
                writer.write("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
                writer.write("Android Version: ${android.os.Build.VERSION.RELEASE}\n")
                writer.write("App Version: ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}\n")
                writer.write("\nStack Trace:\n")
                writer.write(Log.getStackTraceString(throwable))
            }
        } catch (e: Exception) {
            Log.e("CrashHandler", "Failed to save crash log", e)
        }
    }

    companion object {
        @Volatile
        private var instance: CrashHandler? = null

        /**
         * 获取单例实例
         */
        fun getInstance(): CrashHandler {
            return instance ?: synchronized(this) {
                instance ?: CrashHandler().also { instance = it }
            }
        }
    }
}

/**
 * 应用类
 * 初始化崩溃处理器
 */
class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // 初始化崩溃处理器
        CrashHandler.getInstance().init(this)
        // 启动时清理过期日志
        Logger.getInstance(this).cleanupOldLogs()
    }
}
