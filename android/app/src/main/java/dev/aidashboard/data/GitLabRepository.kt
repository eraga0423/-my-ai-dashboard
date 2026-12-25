package dev.aidashboard.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl

class GitLabRepository(
    private val store: SessionStore,
    private val api: GitLabApi,
    val compareBases: CompareBases,
) {
    private val _session = MutableStateFlow(store.load())
    val session: StateFlow<Session?> = _session

    /** true, если GitLab отклонил сохранённый токен. */
    var tokenRejected = false
        private set

    val lastServer get() = store.lastServer

    suspend fun connect(server: HttpUrl, token: String) {
        val user = api.user(server, token)
        val session = Session(server.toString(), user.username, token)
        // ID проектов на другом сервере означают другие проекты.
        if (session.server != store.lastServer) compareBases.clear()
        store.save(session)
        tokenRejected = false
        _session.value = session
    }

    fun disconnect() {
        store.clearToken()
        compareBases.clear()
        tokenRejected = false
        _session.value = null
    }

    suspend fun <T> read(block: suspend GitLabApi.(Session) -> T): T {
        val current = current()
        try {
            return api.block(current)
        } catch (e: ApiException) {
            if (e.code == 401 && _session.value == current) {
                store.clearToken()
                tokenRejected = true
                _session.value = null
            }
            throw e
        }
    }

    // На эти запросы GitLab отвечает 401 и тогда, когда у пользователя просто нет права одобрять,
    // поэтому токен здесь не сбрасывается.
    suspend fun approve(project: String, iid: Long, sha: String) = api.approve(current(), project, iid, sha)

    suspend fun unapprove(project: String, iid: Long) = api.unapprove(current(), project, iid)

    private fun current(): Session = _session.value ?: throw ApiException(401, "GitLab не подключён")
}
