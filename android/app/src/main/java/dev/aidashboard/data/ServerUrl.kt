package dev.aidashboard.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val LOCAL_HOSTS = setOf("10.0.2.2", "localhost", "127.0.0.1")

/**
 * Приводит введённый адрес к корню сервера. Возвращает null, если адрес некорректен
 * или использует HTTP: он допустим только для локального backend в debug-сборке.
 */
fun parseServerUrl(input: String, allowLocalHttp: Boolean): HttpUrl? {
    val text = input.trim()
    if (text.isEmpty()) return null
    val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (!url.isHttps && !(allowLocalHttp && url.host in LOCAL_HOSTS)) return null
    return url.newBuilder().encodedPath("/").query(null).fragment(null).build()
}
