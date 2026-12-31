package com.example.gifconverter.processor

import android.os.Build
import com.example.gifconverter.Logger
import com.example.gifconverter.converter.ConversionStage
import com.example.gifconverter.converter.VideoConverter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 子进程运行层（重构阶段2 自 MediaProcessor 迁出）：启动、输出 drain、
 * 双进程轮询等待、取消/超时收尾与强杀。取消状态由调用方以 [isCancelled]
 * 注入，本类不持有转换全局状态。
 */
class ProcessRunner(
    private val logger: Logger,
    private val isCancelled: () -> Boolean
) {

    companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val THREAD_JOIN_TIMEOUT_MS = 500L
        private const val POLL_INTERVAL_MS = 50L
        // destroy 后等待进程退出的宽限，超时强杀
        const val DESTROY_GRACE_MS = 2000L
        const val FORCE_KILL_GRACE_MS = 1000L
        // stderr/stdout 只保留尾部，避免无上限累积 OOM
        const val MAX_TAIL_CHARS = 64 * 1024
    }

    fun startProcess(command: List<String>, nativeLibPath: String): Process {
        val processBuilder = ProcessBuilder(command)
        val env = processBuilder.environment()
        val existingLdPath = env["LD_LIBRARY_PATH"] ?: ""
        env["LD_LIBRARY_PATH"] = if (existingLdPath.isEmpty()) {
            nativeLibPath
        } else {
            "$nativeLibPath:$existingLdPath"
        }
        env["LD_PRELOAD"] = ""
        return processBuilder.start()
    }

    /**
     * 按行读取子进程输出到尾部缓冲；onLine 回调（进度解析）异常被隔离，
     * 不得中断 drain。线程为 daemon 并命名，便于排查。
     */
    fun startLineReader(
        name: String,
        stream: InputStream,
        tail: TailBuffer,
        onLine: ((String) -> Unit)?
    ): Thread {
        val thread = Thread {
            val reader = BufferedReader(InputStreamReader(stream))
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    tail.appendLine(line)
                    try {
                        onLine?.invoke(line)
                    } catch (e: Exception) {
                        logger.w("MediaProcessor", "输出行处理异常，已忽略: ${e.message}")
                    }
                }
            } catch (e: IOException) {
                // 进程被结束/流被关闭时属预期路径
            } finally {
                safeClose(reader)
            }
        }.apply {
            isDaemon = true
            this.name = name
        }
        thread.start()
        return thread
    }

    /** 按字节 drain 子进程输出（不假设行结构），只保留尾部文本。 */
    fun startByteDrain(name: String, stream: InputStream, tail: TailBuffer): Thread {
        val thread = Thread {
            val buffer = ByteArray(BUFFER_SIZE)
            try {
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        tail.appendText(String(buffer, 0, read, Charsets.UTF_8))
                    }
                }
            } catch (e: IOException) {
                // 进程被结束/流被关闭时属预期路径
            } finally {
                safeClose(stream)
            }
        }.apply {
            isDaemon = true
            this.name = name
        }
        thread.start()
        return thread
    }

    /**
     * 双进程轮询等待（C-I2/C-I5）：
     * - 统一总 deadline，不叠加；
     * - 任一进程非零退出立即 destroy 另一个，宽限后强杀，仍不退出则放弃等待；
     * - 取消标志/协程取消/线程中断均能打断等待，结束子进程后抛
     *   CancellationException，中断标志不被吞。
     * @return ffmpeg 与 gifski 的退出码（被放弃等待的进程记 -1）
     */
    fun waitForProcesses(
        ffmpegProcess: Process,
        gifskiProcess: Process,
        callerJob: Job?,
        timeoutMs: Long,
        // 停滞检测（阶段2）：lastActivityNanos 由管道/进度线程更新，
        // 超过 stallTimeoutMs 无进展判定挂死，不再等满总超时
        stallTimeoutMs: Long = Long.MAX_VALUE,
        lastActivityNanos: () -> Long = { System.nanoTime() },
        onFfmpegDone: () -> Unit
    ): Pair<Int, Int> {
        val deadlineNanos =
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var ffmpegExit: Int? = null
        var gifskiExit: Int? = null
        var survivorDeadlineNanos: Long? = null
        var forceKillSent = false

        while (ffmpegExit == null || gifskiExit == null) {
            if (isCancelled() || callerJob?.isActive == false) {
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw CancellationException("转换已取消")
            }
            val now = System.nanoTime()
            if (now >= deadlineNanos) {
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw VideoConverter.ConversionException(
                    "转换超时（${timeoutMs / 1000}秒）",
                    ConversionStage.GIF_GENERATION
                )
            }

            if (ffmpegExit == null) {
                ffmpegExit = exitCodeOrNull(ffmpegProcess)
                if (ffmpegExit != null) {
                    if (ffmpegExit == 0) {
                        runCatching { onFfmpegDone() }
                    } else if (gifskiExit == null && survivorDeadlineNanos == null) {
                        // ffmpeg 已失败，gifski 无帧可收，立即终止而不是干等
                        runCatching { gifskiProcess.destroy() }
                        survivorDeadlineNanos =
                            now + TimeUnit.MILLISECONDS.toNanos(DESTROY_GRACE_MS)
                    }
                }
            }
            if (gifskiExit == null) {
                gifskiExit = exitCodeOrNull(gifskiProcess)
                if (gifskiExit != null && gifskiExit != 0 &&
                    ffmpegExit == null && survivorDeadlineNanos == null
                ) {
                    // gifski 已失败，ffmpeg 继续写管道只会阻塞/破裂，立即终止
                    runCatching { ffmpegProcess.destroy() }
                    survivorDeadlineNanos =
                        now + TimeUnit.MILLISECONDS.toNanos(DESTROY_GRACE_MS)
                }
            }
            if (ffmpegExit != null && gifskiExit != null) {
                break
            }

            // 只在 ffmpeg 存活期判停滞：ffmpeg 结束后 gifski 收尾编码
            // 可能长时间无输出，此时靠总超时兜底，避免误杀正常长转换
            if (ffmpegExit == null && stallTimeoutMs != Long.MAX_VALUE &&
                now - lastActivityNanos() >
                TimeUnit.MILLISECONDS.toNanos(stallTimeoutMs)
            ) {
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw VideoConverter.ConversionException(
                    "转换长时间无进展（${stallTimeoutMs / 1000}秒无数据），已终止",
                    ConversionStage.GIF_GENERATION
                )
            }

            val survivorDeadline = survivorDeadlineNanos
            if (survivorDeadline != null && now >= survivorDeadline) {
                if (!forceKillSent) {
                    listOf(ffmpegProcess, gifskiProcess)
                        .filter { exitCodeOrNull(it) == null }
                        .forEach { forceDestroy(it) }
                    forceKillSent = true
                    survivorDeadlineNanos =
                        now + TimeUnit.MILLISECONDS.toNanos(FORCE_KILL_GRACE_MS)
                } else {
                    // 强杀后仍不退出：放弃等待（finally 还会再尝试结束），
                    // 不让真实错误被无限等待掩盖
                    logger.w("MediaProcessor", "子进程强杀后仍未退出，放弃等待")
                    if (ffmpegExit == null) ffmpegExit = -1
                    if (gifskiExit == null) gifskiExit = -1
                    break
                }
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                // 恢复中断标志，并结束子进程，避免留下孤儿进程
                Thread.currentThread().interrupt()
                destroyAllAndWait(listOf(ffmpegProcess, gifskiProcess))
                throw CancellationException("转换等待被中断")
            }
        }
        return (ffmpegExit ?: -1) to (gifskiExit ?: -1)
    }

    /** 进程已退出返回退出码，未退出返回 null（兼容 API 21，不用 isAlive/waitFor 超时版）。 */
    fun exitCodeOrNull(process: Process): Int? {
        return try {
            process.exitValue()
        } catch (e: IllegalThreadStateException) {
            null
        }
    }

    /**
     * 并行结束一组进程：先全部 destroy，宽限后对仍存活者强杀再等一轮。
     * 强杀 destroyForcibly 是 API 26+，低版本回退为再次 destroy 并轮询等待
     * （C-S1 兼容，不调用 API 26+ 的 waitFor(timeout, TimeUnit)）。
     */
    fun destroyAllAndWait(processes: List<Process>) {
        val alive = processes.filter { exitCodeOrNull(it) == null }
        if (alive.isEmpty()) {
            return
        }
        alive.forEach { process -> runCatching { process.destroy() } }
        if (awaitAllExitQuietly(alive, DESTROY_GRACE_MS)) {
            return
        }
        alive.filter { exitCodeOrNull(it) == null }
            .forEach { process -> forceDestroy(process) }
        if (!awaitAllExitQuietly(alive, FORCE_KILL_GRACE_MS)) {
            logger.w("MediaProcessor", "进程在 destroy 后仍未退出")
        }
    }

    /** 强杀进程：API 26+ 用 destroyForcibly，低版本只能再次 destroy。 */
    fun forceDestroy(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { process.destroyForcibly() }
        } else {
            runCatching { process.destroy() }
        }
    }

    /** 等待一组进程全部退出，超时返回 false；不吞中断标志。 */
    fun awaitAllExitQuietly(processes: List<Process>, timeoutMs: Long): Boolean {
        var restoreInterrupt = Thread.interrupted()
        try {
            val deadlineNanos =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                if (processes.all { exitCodeOrNull(it) != null }) {
                    return true
                }
                val remainingMs =
                    TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) {
                    return processes.all { exitCodeOrNull(it) != null }
                }
                try {
                    Thread.sleep(minOf(POLL_INTERVAL_MS, remainingMs))
                } catch (e: InterruptedException) {
                    restoreInterrupt = true
                    return processes.all { exitCodeOrNull(it) != null }
                }
            }
        } finally {
            if (restoreInterrupt) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun safeInterrupt(thread: Thread?) {
        try {
            thread?.interrupt()
        } catch (e: Exception) {
        }
    }

    fun safeClose(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (e: Exception) {
        }
    }

    /**
     * 线程安全的尾部缓冲：只保留最后 maxChars 字符，
     * 读取线程追加、主线程取快照互不干扰，也不会无上限增长 OOM。
     */
    class TailBuffer(private val maxChars: Int) {
        private val buffer = StringBuilder()

        @Synchronized
        fun appendLine(line: String) {
            buffer.append(line).append('\n')
            trimIfNeeded()
        }

        @Synchronized
        fun appendText(text: String) {
            buffer.append(text)
            trimIfNeeded()
        }

        fun trimIfNeeded() {
            // 超过上限两倍才裁剪，避免每行都做大块 memmove
            if (buffer.length > maxChars * 2) {
                buffer.delete(0, buffer.length - maxChars)
            }
        }

        @Synchronized
        fun snapshot(): String = buffer.toString()

        @Synchronized
        fun isNotEmpty(): Boolean = buffer.isNotEmpty()
    }
}
