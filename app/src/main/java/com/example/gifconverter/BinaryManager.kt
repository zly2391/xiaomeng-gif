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
        // 校验 ELF 头（魔数+64 位+小端+e_machine=AArch64，阶段6 S8b），
        // 提前发现打包截断/架构错配，而不是等进程启动失败才报管道错误。
        // 版本无法在不执行二进制的前提下预检，靠构建记录与 CI 断言。
        val header = ByteArray(ELF_HEADER_BYTES)
        val read = try {
            file.inputStream().use { input ->
                var total = 0
                while (total < header.size) {
                    val n = input.read(header, total, header.size - total)
                    if (n < 0) break
                    total += n
                }
                total
            }
        } catch (e: Exception) {
            return "$name 组件无法读取（${e.message}），请重新安装应用"
        }
        return elfHeaderError(header.copyOf(read), name, file.name)
    }

    companion object {
        // 预编译 .so 仅提供 arm64-v8a，与 build.gradle 的 ABI splits 保持一致
        private const val SUPPORTED_ABI = "arm64-v8a"
        private const val ELF_HEADER_BYTES = 64
        // ELF e_machine: EM_AARCH64 = 183
        private const val EM_AARCH64 = 183

        /**
         * ELF 头校验（纯函数，可单测）：魔数、EI_CLASS=2（64 位）、
         * EI_DATA=1（小端）、e_machine（偏移 18，小端 u16）=AArch64。
         * @return null 通过；否则可直接展示的错误信息
         */
        internal fun elfHeaderError(
            header: ByteArray,
            name: String,
            fileName: String
        ): String? {
            val isElf = header.size >= 20 &&
                header[0] == 0x7F.toByte() &&
                header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte()
            if (!isElf) {
                return "$name 组件损坏（$fileName 不是有效的可执行文件），请重新安装应用"
            }
            if (header[4] != 2.toByte() || header[5] != 1.toByte()) {
                return "$name 组件架构不匹配（$fileName 不是 64 位小端 ELF），请重新安装应用"
            }
            val machine = (header[18].toInt() and 0xFF) or
                ((header[19].toInt() and 0xFF) shl 8)
            if (machine != EM_AARCH64) {
                return "$name 组件架构不匹配（$fileName 不是 arm64 架构），请重新安装应用"
            }
            return null
        }
    }
}
