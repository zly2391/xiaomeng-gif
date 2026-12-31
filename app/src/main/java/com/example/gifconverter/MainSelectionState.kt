package com.example.gifconverter

import android.os.Bundle
import com.example.gifconverter.editor.TextOverlayConfig
import com.example.gifconverter.editor.TimeRange

// 阶段6下半自 MainActivity 迁出（只搬不改语义）：选片快照与 Bundle 编解码。
/**
 * 主页选片全套状态快照：重选回滚与 onSaveInstanceState 共用同一结构。
 * segments 须为深拷贝（TimeRange 字段可变），由 capture/apply 两侧保证。
 */
internal data class MainSelectionSnapshot(
    val videoUriString: String?,
    val videoDuration: Int,
    val segmentStart: Int,
    val segmentEnd: Int,
    val segments: List<TimeRange>,
    val cropLeft: Float,
    val cropTop: Float,
    val cropRight: Float,
    val cropBottom: Float,
    val textOverlay: TextOverlayConfig,
    val estimateKey: String?,
    val estimateBytes: Long,
    val estimateExact: Boolean
)

/** 片段列表扁平化为 [start0, end0, start1, end1, ...]（Bundle/编辑器回传同格式） */
internal fun flattenSegments(segments: List<TimeRange>): LongArray {
    val result = LongArray(segments.size * 2)
    segments.forEachIndexed { index, range ->
        result[index * 2] = range.start
        result[index * 2 + 1] = range.end
    }
    return result
}

/** 解析扁平片段数组；奇数尾巴与 end<=start 的无效区间丢弃 */
internal fun parseSegmentArray(array: LongArray?): List<TimeRange> {
    if (array == null || array.size < 2) return emptyList()
    val result = mutableListOf<TimeRange>()
    var index = 0
    while (index + 1 < array.size) {
        val start = array[index]
        val end = array[index + 1]
        if (end > start) {
            result.add(TimeRange(start, end))
        }
        index += 2
    }
    return result
}

/** 编辑器返回后主页该做什么（纯判定，可单测） */
internal enum class EditorReturnAction {
    COMMIT_NEW_SELECTION,
    ROLLBACK_PREVIOUS_SELECTION,
    KEEP_CURRENT_SELECTION
}

/**
 * 编辑器确认才提交新选片；取消且有选片前快照则完整回滚
 * （首次选片快照为空状态，回滚后仍为空）；无快照的取消不改动当前状态。
 */
internal fun resolveEditorReturnAction(
    hasPendingReselect: Boolean,
    editorConfirmed: Boolean
): EditorReturnAction = when {
    editorConfirmed -> EditorReturnAction.COMMIT_NEW_SELECTION
    hasPendingReselect -> EditorReturnAction.ROLLBACK_PREVIOUS_SELECTION
    else -> EditorReturnAction.KEEP_CURRENT_SELECTION
}

/** 快照全部字段落 Bundle：Uri/时长/起止/片段/裁剪四值/文字全字段/预估缓存 */
internal fun writeSnapshotToBundle(
    bundle: Bundle,
    prefix: String,
    snapshot: MainSelectionSnapshot
) {
    bundle.putBoolean(prefix + "has_snapshot", true)
    bundle.putString(prefix + "video_uri", snapshot.videoUriString)
    bundle.putInt(prefix + "video_duration", snapshot.videoDuration)
    bundle.putInt(prefix + "segment_start", snapshot.segmentStart)
    bundle.putInt(prefix + "segment_end", snapshot.segmentEnd)
    bundle.putLongArray(prefix + "segments", flattenSegments(snapshot.segments))
    bundle.putFloat(prefix + "crop_left", snapshot.cropLeft)
    bundle.putFloat(prefix + "crop_top", snapshot.cropTop)
    bundle.putFloat(prefix + "crop_right", snapshot.cropRight)
    bundle.putFloat(prefix + "crop_bottom", snapshot.cropBottom)
    val text = snapshot.textOverlay
    bundle.putString(prefix + "text", text.text)
    bundle.putInt(prefix + "text_color", text.colorArgb)
    bundle.putBoolean(prefix + "text_stroke_enabled", text.strokeEnabled)
    bundle.putInt(prefix + "text_stroke_color", text.strokeColorArgb)
    bundle.putBoolean(prefix + "text_bold", text.bold)
    bundle.putFloat(prefix + "text_size_percent", text.sizePercent)
    bundle.putFloat(prefix + "text_pos_x", text.posX)
    bundle.putFloat(prefix + "text_pos_y", text.posY)
    bundle.putFloat(prefix + "text_opacity", text.opacity)
    bundle.putString(prefix + "estimate_key", snapshot.estimateKey)
    bundle.putLong(prefix + "estimate_bytes", snapshot.estimateBytes)
    bundle.putBoolean(prefix + "estimate_exact", snapshot.estimateExact)
}

internal fun readSnapshotFromBundle(
    bundle: Bundle,
    prefix: String
): MainSelectionSnapshot? {
    if (!bundle.getBoolean(prefix + "has_snapshot", false)) return null
    val defaults = TextOverlayConfig()
    return MainSelectionSnapshot(
        videoUriString = bundle.getString(prefix + "video_uri"),
        videoDuration = bundle.getInt(prefix + "video_duration", 0),
        segmentStart = bundle.getInt(prefix + "segment_start", 0),
        segmentEnd = bundle.getInt(prefix + "segment_end", 0),
        segments = parseSegmentArray(bundle.getLongArray(prefix + "segments")),
        cropLeft = bundle.getFloat(prefix + "crop_left", 0f),
        cropTop = bundle.getFloat(prefix + "crop_top", 0f),
        cropRight = bundle.getFloat(prefix + "crop_right", 1f),
        cropBottom = bundle.getFloat(prefix + "crop_bottom", 1f),
        textOverlay = TextOverlayConfig(
            text = bundle.getString(prefix + "text") ?: "",
            colorArgb = bundle.getInt(prefix + "text_color", defaults.colorArgb),
            strokeEnabled = bundle.getBoolean(prefix + "text_stroke_enabled", true),
            strokeColorArgb = bundle.getInt(
                prefix + "text_stroke_color", defaults.strokeColorArgb
            ),
            bold = bundle.getBoolean(prefix + "text_bold", true),
            sizePercent = bundle.getFloat(
                prefix + "text_size_percent", defaults.sizePercent
            ),
            posX = bundle.getFloat(prefix + "text_pos_x", defaults.posX),
            posY = bundle.getFloat(prefix + "text_pos_y", defaults.posY),
            opacity = bundle.getFloat(prefix + "text_opacity", defaults.opacity)
        ).sanitized(),
        estimateKey = bundle.getString(prefix + "estimate_key"),
        estimateBytes = bundle.getLong(prefix + "estimate_bytes", 0L),
        estimateExact = bundle.getBoolean(prefix + "estimate_exact", false)
    )
}

