package com.example.gifconverter

import android.content.Context
import android.os.Build
import java.io.File

class BinaryManager(context: Context) {

    // 只持有 applicationContext，避免长生命周期持有 Activity 造成泄漏
    private val appContext: Context = context.applicationContext

    // 自 Android 10 起 W^X 策略禁止执行应用可写目录中的文件，
    // nativeLibraryDir 是预编译 .so 唯一可被 ProcessBuilder 直接执行的合法路径
    fun getFfmpegPath(): String =
        "${appContext.applicationInfo.nativeLibraryDir}/libffmpeg.so"

    fun getGifskiPath(): String =
        "${appContext.applicationInfo.nativeLibraryDir}/libgifski.so"

    fun getBinaryInfo(): String {
        return "FFmpeg: ${getFfmpegPath()}\nGifski: ${getGifskiPath()}\n" +
            "设备 ABI: ${Build.SUPPORTED_ABIS.joinToString()}"
    }

    /**
     * 转换前预检二进制：ABI 是否匹配、.so 是否存在/非空/可执行/ELF 头是否正常。
     * @return null 表示预检通过；否则返回可直接展示给用户的明确错误信息
     */
    fun checkBinaries(): String? {
        if (!Build.SUPPORTED_ABIS.contains(SUPPORTED_ABI)) {
            return "当前设备架构（${Build.SUPPORTED_ABIS.joinToString()}）不受支持，" +
                "本应用仅支持 $SUPPORTED_ABI 设备"
        }
        val nativeDir = appContext.applicationInfo.nativeLibraryDir
        if (nativeDir.isNullOrEmpty()) {
            return "无法定位应用的 native 库目录，二进制组件不可用"
        }
        checkBinaryFile(File(getFfmpegPath()), "FFmpeg")?.let { return it }
        checkBinaryFile(File(getGifskiPath()), "Gifski")?.let { return it }
        return null
    }

    private fun checkBinaryFile(file: File, name: String): String? {
        if (!file.isFile) {
            return "$name 组件缺失（${file.name} 不存在），请重新安装应用"
        }
        if (file.length() <= 0L) {
            return "$name 组件损坏（${file.name} 为空文件），请重新安装应用"
        }
        if (!file.canExecute()) {
            return "$name 组件不可执行（${file.name} 无执行权限），请重新安装应用"
        }
        // 校验 ELF 魔数，提前发现打包截断/架构错配，而不是等进程启动失败才报管道错误
        val magic = ByteArray(4)
        val read = try {
            file.inputStream().use { it.read(magic) }
        } catch (e: Exception) {
            return "$name 组件无法读取（${e.message}），请重新安装应用"
        }
        val isElf = read == 4 &&
            magic[0] == 0x7F.toByte() &&
            magic[1] == 'E'.code.toByte() &&
            magic[2] == 'L'.code.toByte() &&
            magic[3] == 'F'.code.toByte()
        if (!isElf) {
            return "$name 组件损坏（${file.name} 不是有效的可执行文件），请重新安装应用"
        }
        return null
    }

    companion object {
        // 预编译 .so 仅提供 arm64-v8a，与 build.gradle 的 ABI splits 保持一致
        private const val SUPPORTED_ABI = "arm64-v8a"
    }
}
