package com.example.gifconverter

import android.content.Context

class BinaryManager(private val context: Context) {

    // Android 14+ 唯一合法的可执行文件路径
    fun getFfmpegPath(): String = 
        "${context.applicationInfo.nativeLibraryDir}/libffmpeg.so"
    
    fun getGifskiPath(): String = 
        "${context.applicationInfo.nativeLibraryDir}/libgifski.so"

    fun getBinaryInfo(): String {
        return "FFmpeg: ${getFfmpegPath()}\nGifski: ${getGifskiPath()}"
    }
}
