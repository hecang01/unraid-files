package com.nasdrop.unraid.util

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * targetSdk 35 起 Android 强制 edge-to-edge，系统不再为内容留出状态栏/导航栏空间。
 * 这里统一在根布局上补齐安全区内边距，并让软键盘弹出时把底部按钮顶上去。
 */
object Insets {

    fun applySystemBars(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }
}
