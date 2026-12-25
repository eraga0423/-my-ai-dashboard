package dev.aidashboard.data

import kotlinx.serialization.DeserializationStrategy
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class HarnessApi(private val client: OkHttpClient = httpClient) {
    /** Сервер выполняет четыре команды git подряд и сам ждёт их до 70 секунд. */
    private val slowClient by lazy { client.newBuilder().readTimeout(80, TimeUnit.SECONDS).build() }

    suspend fun login(server: HttpUrl, username: String, password: String): LoginResponse {
        val body = HarnessJson.encodeToString(LoginRequest.serializer(), LoginRequest(username, password))
        val request = Request.Builder()
            .url(server.endpoint("auth", "login"))
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        return client.fetch(request, LoginResponse.serializer()).data
    }

    suspend fun tasks(server: HttpUrl, token: String): TasksResponse =
        get(server.endpoint("tasks"), token, TasksResponse.serializer())

    suspend fun task(server: HttpUrl, token: String, id: String): TaskDetail =
        get(server.endpoint("tasks", id), token, TaskDetail.serializer())

    suspend fun git(server: HttpUrl, token: String, id: String): GitInfo =
        get(server.endpoint("tasks", id, "git"), token, GitInfo.serializer(), slowClient)

    private suspend fun <T> get(
        url: HttpUrl,
        token: String,
        type: DeserializationStrategy<T>,
        client: OkHttpClient = this.client,
    ): T =
        client.fetch(Request.Builder().url(url).header("Authorization", "Bearer $token").build(), type).data

    private fun HttpUrl.endpoint(vararg segments: String): HttpUrl =
        newBuilder().addPathSegments("api/v1").apply { segments.forEach(::addPathSegment) }.build()
}
