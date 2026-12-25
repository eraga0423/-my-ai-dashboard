package dev.aidashboard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(val code: Int, message: String) : IOException(message)

/** Ответ получен, но показать его нельзя; сообщение уже понятно пользователю. */
class DataException(message: String, cause: Throwable? = null) : IOException(message, cause)

class Reply<T>(val data: T, val headers: Headers)

internal val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

internal val httpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // Не позволяем редиректу увести запрос с токеном с HTTPS на HTTP.
        .followSslRedirects(false)
        .build()
}

internal suspend fun <T> OkHttpClient.fetch(request: Request, type: DeserializationStrategy<T>): Reply<T> {
    val response = newCall(request).await()
    return withContext(Dispatchers.IO) {
        response.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw ApiException(it.code, errorDetail(text) ?: "HTTP ${it.code}")
            try {
                Reply(HarnessJson.decodeFromString(type, text), it.headers)
            } catch (e: SerializationException) {
                throw DataException("Сервер вернул неожиданный ответ", e)
            }
        }
    }
}

/** Конец текста; [skipped] — сколько байт перед ним пропущено. */
class Tail(val text: String, val skipped: Long)

/** Держит в памяти только последние [limit] байт: лог CI может занимать десятки мегабайт. */
internal suspend fun OkHttpClient.fetchTail(request: Request, limit: Long): Tail {
    val response = newCall(request).await()
    return withContext(Dispatchers.IO) {
        response.use {
            val source = it.body?.source() ?: return@use Tail("", 0)
            if (!it.isSuccessful) throw ApiException(it.code, errorDetail(source.readUtf8()) ?: "HTTP ${it.code}")
            val buffer = Buffer()
            var skipped = 0L
            while (source.read(buffer, CHUNK) != -1L) {
                ensureActive()
                val extra = buffer.size - limit
                if (extra > 0) {
                    buffer.skip(extra)
                    skipped += extra
                }
            }
            if (skipped > 0) {
                // Начало оставшегося текста попадает в середину строки, а то и символа.
                val partial = buffer.indexOf('\n'.code.toByte()) + 1
                buffer.skip(partial)
                skipped += partial
            }
            Tail(buffer.readUtf8(), skipped)
        }
    }
}

private const val CHUNK = 64L * 1024

/** Harness сообщает об ошибке в detail, GitLab — в message, error_description или error. */
private fun errorDetail(text: String): String? = try {
    val body = HarnessJson.parseToJsonElement(text) as? JsonObject
    listOf("detail", "message", "error_description", "error")
        .firstNotNullOfOrNull { (body?.get(it) as? JsonPrimitive)?.contentOrNull }
} catch (_: SerializationException) {
    null
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) =
            cont.resume(response) { _, value, _ -> value.close() }
    })
}
