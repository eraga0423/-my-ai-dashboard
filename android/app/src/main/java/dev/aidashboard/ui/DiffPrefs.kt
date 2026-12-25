package dev.aidashboard.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Настройки просмотра изменений, общие для всех файлов. */
class DiffPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("diff", Context.MODE_PRIVATE)

    var wrap by mutableStateOf(prefs.getBoolean(WRAP, true))
        private set
    var fontSize by mutableStateOf(prefs.getInt(FONT, 12).coerceIn(FONT_SIZES))
        private set

    fun toggleWrap() {
        wrap = !wrap
        prefs.edit().putBoolean(WRAP, wrap).apply()
    }

    fun resize(delta: Int) {
        fontSize = (fontSize + delta).coerceIn(FONT_SIZES)
        prefs.edit().putInt(FONT, fontSize).apply()
    }

    companion object {
        val FONT_SIZES = 9..20
        private const val WRAP = "wrap"
        private const val FONT = "font"
    }
}
