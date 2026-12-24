package com.example.gifconverter.editor

data class TimeRange(
    var start: Long = 0,
    var end: Long = 0
) {
    val duration: Long
        get() = end - start

    fun isValid(): Boolean {
        return start >= 0 && end > start
    }

    fun copy(): TimeRange {
        return TimeRange(start, end)
    }

    fun contains(time: Long): Boolean {
        return time >= start && time <= end
    }

    fun intersects(other: TimeRange): Boolean {
        return start < other.end && end > other.start
    }

    override fun toString(): String {
        return "TimeRange(start=$start, end=$end, duration=$duration)"
    }
}