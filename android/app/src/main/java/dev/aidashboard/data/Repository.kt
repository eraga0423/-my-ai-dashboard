package dev.aidashboard.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

class Repository(private val store: SessionStore, private val api: HarnessApi) {
    private val _session = MutableStateFlow(store.load())
    val session: StateFlow<Session?> = _session

    /** true, если сервер отклонил сохранённый токен и нужно войти заново. */
    var sessionExpired = false
        private set

    val lastServer get() = store.lastServer
    val lastUsername get() = store.lastUsername

    suspend fun login(server: HttpUrl, username: String, password: String) {
        val response = api.login(server, username, password)
        val session = Session(server.toString(), response.username, response.accessToken)
        store.save(session)
        sessionExpired = false
        _session.value = session
    }

    fun logout() {
        store.clearToken()
        sessionExpired = false
        _session.value = null
    }

    suspend fun tasks(): TasksResponse = authorized { api.tasks(it.server.toHttpUrl(), it.token) }

    suspend fun task(id: String): TaskDetail = authorized { api.task(it.server.toHttpUrl(), it.token, id) }

    suspend fun git(id: String): GitInfo = authorized { api.git(it.server.toHttpUrl(), it.token, id) }

    private suspend fun <T> authorized(block: suspend (Session) -> T): T {
        val current = _session.value ?: throw ApiException(401, "Нужно войти")
        try {
            return block(current)
        } catch (e: ApiException) {
            // Запоздалый ответ на старый токен не должен сбрасывать новую сессию.
            if (e.code == 401 && _session.value == current) {
                store.clearToken()
                sessionExpired = true
                _session.value = null
            }
            throw e
        }
    }
}
