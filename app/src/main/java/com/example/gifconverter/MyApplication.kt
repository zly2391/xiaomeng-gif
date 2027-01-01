package com.example.gifconverter

import android.app.Application

/**
 * 应用类（阶段6 自 CrashHandler.kt 迁出独立文件）：
 * 初始化崩溃处理器并清理过期日志。
 */
class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeMode.apply(this)
        CrashHandler.getInstance().init(this)
        Logger.getInstance(this).cleanupOldLogs()
    }
}
