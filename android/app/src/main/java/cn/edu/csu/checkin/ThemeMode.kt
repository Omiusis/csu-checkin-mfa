package cn.edu.csu.checkin

import androidx.appcompat.app.AppCompatDelegate

/** 明暗模式三态，对应设置页的三个 Chip。 */
object ThemeMode {
    const val FOLLOW = 0
    const val LIGHT = 1
    const val DARK = 2

    fun toDelegate(mode: Int): Int = when (mode) {
        LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
        DARK -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
}
