package com.example.gifconverter.exception

import android.content.Context
import android.widget.Toast
import java.io.PrintWriter
import java.io.StringWriter

sealed class AppException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    class PermissionException(message: String) : AppException(message)
    class FileException(message: String, cause: Throwable? = null) : AppException(message, cause)
    class ConversionException(message: String, cause: Throwable? = null) : AppException(message, cause)
    class NetworkException(message: String, cause: Throwable? = null) : AppException(message, cause)
    class InvalidInputException(message: String) : AppException(message)

    companion object {

        fun handle(context: Context?, exception: AppException) {
            when (exception) {
                is PermissionException -> {
                    logError("AppException", "权限错误: ${exception.message}")
                    showToast(context, "权限错误: ${exception.message}")
                }
                is FileException -> {
                    logError("AppException", "文件错误: ${exception.message}", exception)
                    showToast(context, "文件操作失败: ${exception.message}")
                }
                is ConversionException -> {
                    logError("AppException", "转换错误: ${exception.message}", exception)
                    showToast(context, "转换失败: ${exception.message}")
                }
                is NetworkException -> {
                    logError("AppException", "网络错误: ${exception.message}", exception)
                    showToast(context, "网络连接失败: ${exception.message}")
                }
                is InvalidInputException -> {
                    logWarning("AppException", "输入错误: ${exception.message}")
                    showToast(context, exception.message ?: "输入无效")
                }
            }
        }

        fun handle(context: Context?, throwable: Throwable) {
            when (throwable) {
                is AppException -> handle(context, throwable)
                is SecurityException -> {
                    logError("AppException", "安全异常: ${throwable.message}", throwable)
                    showToast(context, "安全错误，请检查权限设置")
                }
                is OutOfMemoryError -> {
                    logError("AppException", "内存不足", throwable)
                    showToast(context, "内存不足，请关闭其他应用后重试")
                }
                else -> {
                    logError("AppException", "未知错误: ${throwable.message}", throwable)
                    showToast(context, "发生未知错误: ${throwable.message}")
                }
            }
        }

        private fun showToast(context: Context?, message: String) {
            context?.let {
                Toast.makeText(it, message, Toast.LENGTH_LONG).show()
            }
        }

        private fun logError(tag: String, message: String, throwable: Throwable? = null) {
            val logMessage = buildString {
                append("[$tag] ERROR: $message")
                throwable?.let {
                    append("\n  Exception: ${it.message}")
                    append("\n  Stack Trace:")
                    append(getStackTraceString(it))
                }
            }
            System.err.println(logMessage)
        }

        private fun logWarning(tag: String, message: String) {
            println("[$tag] WARN: $message")
        }

        private fun getStackTraceString(throwable: Throwable): String {
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            throwable.printStackTrace(pw)
            return sw.toString()
        }
    }
}