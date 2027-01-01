package com.example.gifconverter

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * 外观主题（LakeUI 双主题）：跟随系统 / 浅色 / 深色。
 * 独立 prefs 文件只存主题选择，不触碰设置参数的键与兼容；
 * 剪辑/裁剪页固定深色沉浸，不受此开关影响（布局固定色）。
 */
object ThemeMode {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private const val PREFS = "ui_theme"
    private const val KEY = "theme_mode"

    /**
     * 安全转型（纯函数）：异类型旧值（字符串/布尔等）不抛
     * ClassCastException，数值互转、字符串尝试解析、其余回退
     * 跟随系统，与 AppConfig 的 prefs 安全读取同一口径。
     */
    internal fun parseMode(value: Any?): Int =
        when (value) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull() ?: SYSTEM
            else -> SYSTEM
        }.coerceIn(SYSTEM, DARK)

    fun current(context: Context): Int =
        parseMode(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all[KEY]
        )

    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (current(context)) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun set(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY, mode.coerceIn(SYSTEM, DARK)).apply()
        apply(context)
    }
}
