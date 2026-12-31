package com.example.gifconverter.editor

/**
 * 剪辑范围持有者（阶段6 死代码清理后仅剩 trimRange）：
 * 旧版 id/uri/contentLength/position/speed/volume 等字段与方法
 * 全仓零读取，已删除；片段本体见 [VideoSegment]。
 */
data class Clip(
    var trimRange: TimeRange = TimeRange(0, 0)
)
