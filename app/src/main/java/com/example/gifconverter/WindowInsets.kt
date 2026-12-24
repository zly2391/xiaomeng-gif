package com.example.gifconverter

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 让底部栏避开系统导航栏：把导航栏高度叠加到原有 paddingBottom 上，
 * 避免 targetSdk 35 强制 edge-to-edge 时按钮被导航栏遮挡。
 *
 * 调用方需在布局中给该 View 设置 android:fitsSystemWindows="true"，
 * 这样 CoordinatorLayout 才会把 WindowInsets 分发给它；
 * 本监听会替代默认的 fitsSystemWindows padding 行为，保留原有四边 padding。
 */
fun View.applyBottomSystemBarPadding() {
    val basePaddingBottom = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(
            view.paddingLeft,
            view.paddingTop,
            view.paddingRight,
            basePaddingBottom + systemBars.bottom
        )
        insets
    }
}
