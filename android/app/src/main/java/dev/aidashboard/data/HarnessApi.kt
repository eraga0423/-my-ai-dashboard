package dev.aidashboard.data

import kotlinx.serialization.DeserializationStrategy
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class HarnessApi(private val client: OkHttpClient = httpClient) {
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

    private suspend fun <T> get(url: HttpUrl, token: String, type: DeserializationStrategy<T>): T =
        client.fetch(Request.Builder().url(url).header("Authorization", "Bearer $token").build(), type).data

    private fun HttpUrl.endpoint(vararg segments: String): HttpUrl =
        newBuilder().addPathSegments("api/v1").apply { segments.forEach(::addPathSegment) }.build()
}
