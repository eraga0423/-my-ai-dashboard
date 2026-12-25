package dev.aidashboard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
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

/** Для запросов, у которых важен только успех: ответ на них бывает и пустым. */
internal suspend fun OkHttpClient.fetchOk(request: Request) {
    val response = newCall(request).await()
    withContext(Dispatchers.IO) {
        response.use {
            if (!it.isSuccessful) throw ApiException(it.code, errorDetail(it.body?.string().orEmpty()) ?: "HTTP ${it.code}")
        }
    }
}

/** OkHttp не повторит такой запрос после обрыва связи: иначе комментарий или запуск мог бы продублироваться. */
internal class OneShotBody(text: String) : RequestBody() {
    private val bytes = text.toByteArray()

    override fun contentType() = JSON_TYPE

    override fun contentLength() = bytes.size.toLong()

    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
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
        .firstNotNullOfOrNull { name -> body?.get(name)?.let(::plainText)?.takeIf { it.isNotBlank() } }
} catch (_: SerializationException) {
    null
}

/** GitLab присылает и строку, и список ошибок, и ошибки по полям: `{"title":["can't be blank"]}`. */
private fun plainText(value: JsonElement): String? = when (value) {
    is JsonPrimitive -> value.contentOrNull
    is JsonArray -> value.mapNotNull(::plainText).joinToString("; ")
    is JsonObject -> value.entries.joinToString("; ") { (field, errors) -> "$field: ${plainText(errors).orEmpty()}" }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) =
            cont.resume(response) { _, value, _ -> value.close() }
    })
}
