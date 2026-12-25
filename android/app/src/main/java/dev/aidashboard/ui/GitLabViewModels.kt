package dev.aidashboard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlBranch
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlDiff
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlTag
import dev.aidashboard.data.MrFilter
import dev.aidashboard.data.Page
import dev.aidashboard.data.parseServerUrl
import dev.aidashboard.data.toFileDiff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class ConnectViewModel(private val repository: GitLabRepository) : ViewModel() {
    val initialServer = repository.lastServer.ifEmpty { "gitlab.com" }

    private val _state = MutableStateFlow(
        LoginState(error = if (repository.tokenRejected) "GitLab больше не принимает токен. Создайте новый." else null),
    )
    val state: StateFlow<LoginState> = _state

    fun connect(serverText: String, token: String) {
        if (_state.value.busy) return
        val server = parseServerUrl(serverText, allowLocalHttp = BuildConfig.DEBUG)
        val clean = token.trim()
        if (server == null) {
            _state.value = LoginState(error = "Укажите адрес GitLab с HTTPS, например gitlab.com")
            return
        }
        // Недопустимые символы нельзя передать в заголовке; обычно это ошибка копирования.
        if (clean.any { it !in '!'..'~' }) {
            _state.value = LoginState(error = "В токене есть лишние символы, скопируйте его ещё раз")
            return
        }
        _state.value = LoginState(busy = true)
        viewModelScope.launch {
            _state.value = try {
                repository.connect(server, clean)
                LoginState()
            } catch (e: IOException) {
                LoginState(
                    error = when ((e as? ApiException)?.code) {
                        401 -> "GitLab не принял токен"
                        403 -> "Токену не хватает прав: нужен scope api"
                        else -> errorText(e)
                    },
                )
            }
        }
    }
}

class GitLabHomeViewModel(repository: GitLabRepository) : ViewModel() {
    val mergeRequests = MrFilter.entries.associateWith { filter ->
        PagedLoader(viewModelScope, GlMergeRequest::id) { page ->
            repository.read { mergeRequests(it, filter, page) }
        }
    }
    val projects = PagedLoader(viewModelScope, { it.id }) { page -> repository.read { projects(it, page) } }
}

class ProjectViewModel(repository: GitLabRepository, project: String) : ViewModel() {
    val mergeRequests = PagedLoader(viewModelScope, GlMergeRequest::id) { page ->
        repository.read { projectMergeRequests(it, project, page) }
    }
    val commits = PagedLoader(viewModelScope, GlCommit::id) { page ->
        repository.read { projectCommits(it, project, null, page) }
    }
    val branches = branchLoader(viewModelScope, repository, project)
    val tags = QueryLoader(viewModelScope, "", GlTag::name) { search, page ->
        repository.read { tags(it, project, search, page) }
    }

    /** Условие — статус пайплайна в GitLab, null означает все. */
    val pipelines = QueryLoader<String?, GlPipeline>(viewModelScope, null, GlPipeline::id) { status, page ->
        repository.read { pipelines(it, project, null, status, page) }
    }
}

fun branchLoader(scope: CoroutineScope, repository: GitLabRepository, project: String) =
    QueryLoader(scope, "", GlBranch::name) { search, page -> repository.read { branches(it, project, search, page) } }

suspend fun Page<GlDiff>.parsed(): Page<FileDiff> =
    withContext(Dispatchers.Default) { Page(items.map(GlDiff::toFileDiff), next) }

class CommitViewModel(private val repository: GitLabRepository, private val project: String, private val sha: String) :
    ViewModel() {
    private val _state = MutableStateFlow(LoadState<GlCommit>())
    val state: StateFlow<LoadState<GlCommit>> = _state
    val diffs = PagedLoader(viewModelScope, FileDiff::path) { page ->
        repository.read { commitDiffs(it, project, sha, page) }.parsed()
    }

    init {
        refresh()
    }

    fun refresh() {
        diffs.refresh()
        _state.update { it.copy(refreshing = it.data != null) }
        viewModelScope.launch {
            try {
                _state.value = LoadState(repository.read { commit(it, project, sha) })
            } catch (e: IOException) {
                _state.update { it.copy(error = errorText(e), refreshing = false) }
            }
        }
    }
}
