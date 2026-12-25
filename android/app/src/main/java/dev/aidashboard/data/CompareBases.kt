package dev.aidashboard.data

import android.content.Context

/** Помнит, с какой веткой пользователь сравнивает остальные ветки проекта. */
class CompareBases(context: Context) {
    private val prefs = context.getSharedPreferences("compare_base", Context.MODE_PRIVATE)

    operator fun get(projectId: Long): String? = prefs.getString("$projectId", null)

    operator fun set(projectId: Long, branch: String) = prefs.edit().putString("$projectId", branch).apply()

    fun clear() = prefs.edit().clear().apply()
}
