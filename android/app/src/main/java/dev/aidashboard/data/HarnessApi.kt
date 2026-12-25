package dev.aidashboard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(val code: Int, message: String) : IOException(message)

class HarnessApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // Не позволяем редиректу увести запрос с токеном с HTTPS на HTTP.
        .followSslRedirects(false)
        .build(),
) {
    suspend fun login(server: HttpUrl, username: String, password: String): LoginResponse {
        val body = HarnessJson.encodeToString(LoginRequest.serializer(), LoginRequest(username, password))
        val request = Request.Builder()
            .url(server.endpoint("auth", "login"))
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        return execute(request, LoginResponse.serializer())
    }

    suspend fun tasks(server: HttpUrl, token: String): TasksResponse =
        get(server.endpoint("tasks"), token, TasksResponse.serializer())

    suspend fun task(server: HttpUrl, token: String, id: String): TaskDetail =
        get(server.endpoint("tasks", id), token, TaskDetail.serializer())

    private suspend fun <T> get(url: HttpUrl, token: String, type: DeserializationStrategy<T>): T =
        execute(Request.Builder().url(url).header("Authorization", "Bearer $token").build(), type)

    private suspend fun <T> execute(request: Request, type: DeserializationStrategy<T>): T {
        val response = client.newCall(request).await()
        return withContext(Dispatchers.IO) {
            response.use {
                val text = it.body?.string().orEmpty()
                if (!it.isSuccessful) throw ApiException(it.code, errorDetail(text) ?: "HTTP ${it.code}")
                try {
                    HarnessJson.decodeFromString(type, text)
                } catch (e: SerializationException) {
                    throw IOException("Сервер вернул неожиданный ответ", e)
                }
            }
        }
    }

    private fun errorDetail(text: String): String? = try {
        val detail = (HarnessJson.parseToJsonElement(text) as? JsonObject)?.get("detail")
        (detail as? JsonPrimitive)?.contentOrNull
    } catch (_: SerializationException) {
        null
    }

    private fun HttpUrl.endpoint(vararg segments: String): HttpUrl =
        newBuilder().addPathSegments("api/v1").apply { segments.forEach(::addPathSegment) }.build()

    private companion object {
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) =
            cont.resume(response) { _, value, _ -> value.close() }
    })
}
