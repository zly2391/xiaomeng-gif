package com.example.gifconverter.editor

import android.net.Uri

data class Clip(
    val id: String,
    val uri: Uri,
    val contentLength: Long,
    val position: Long = 0,
    var trimRange: TimeRange = TimeRange(0, 0),  // 避免使用 contentLength 作为默认值，防止初始化顺序问题
    var speed: Float = 1.0f,
    var isMuted: Boolean = false,
    var volume: Float = 1.0f
) {
    val trimLength: Long
        get() = trimRange.duration

    val endPosition: Long
        get() = position + trimLength

    val contentRange: TimeRange
        get() = TimeRange(0, contentLength)

    fun getTrimmedStart(): Long {
        return trimRange.start
    }

    fun getTrimmedEnd(): Long {
        return trimRange.end
    }

    fun setTrimRange(start: Long, end: Long) {
        trimRange = TimeRange(start.coerceAtLeast(0), end.coerceAtMost(contentLength))
    }

    fun applyTrim(): Pair<Long, Long> {
        return Pair(trimRange.start, trimRange.duration)
    }

    override fun toString(): String {
        return "Clip(id=$id, position=$position, trimRange=$trimRange, speed=$speed)"
    }
}