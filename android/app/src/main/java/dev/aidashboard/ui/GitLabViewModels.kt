package dev.aidashboard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlApprovals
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

data class MrDetails(val mr: GlMergeRequest, val approvals: GlApprovals?)

data class ActionState(val busy: Boolean = false, val error: String? = null)

/**
 * MR обновляется только по команде пользователя: одобрение относится к версии,
 * которая была на экране, а не к незаметно подгруженной.
 */
class MrViewModel(
    private val repository: GitLabRepository,
    private val project: String,
    private val iid: Long,
) : ViewModel() {
    private val _state = MutableStateFlow(LoadState<MrDetails>())
    val state: StateFlow<LoadState<MrDetails>> = _state
    private val _action = MutableStateFlow(ActionState())
    val action: StateFlow<ActionState> = _action

    val commits = PagedLoader(viewModelScope, GlCommit::id) { page ->
        repository.read { mrCommits(it, project, iid, page) }
    }
    val diffs = PagedLoader(viewModelScope, FileDiff::path) { page ->
        repository.read { mrDiffs(it, project, iid, page) }.parsed()
    }

    val pipelines = PagedLoader(viewModelScope, GlPipeline::id) { page ->
        repository.read { mrPipelines(it, project, iid, page) }
    }

    init {
        viewModelScope.launch { load() }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        _action.value = ActionState()
        viewModelScope.launch {
            // Сначала версия MR, потом изменения: иначе можно одобрить то, чего не было на экране.
            load()
            listOf(commits, diffs, pipelines).filter { it.state.value.loaded }.forEach { it.refresh() }
        }
    }

    fun approve(sha: String) = act { repository.approve(project, iid, sha) }

    fun unapprove() = act { repository.unapprove(project, iid) }

    private suspend fun load() {
        try {
            val mr = repository.read { mergeRequest(it, project, iid) }
            _state.value = LoadState(MrDetails(mr, loadApprovals()))
        } catch (e: IOException) {
            _state.update { it.copy(error = errorText(e), refreshing = false) }
        }
    }

    private suspend fun loadApprovals(): GlApprovals? = try {
        repository.read { approvals(it, project, iid) }
    } catch (e: ApiException) {
        // Сведения об одобрениях бывают закрыты, сам MR при этом читается.
        if (e.code == 403 || e.code == 404) null else throw e
    }

    private fun act(block: suspend () -> Unit) {
        if (_action.value.busy) return
        _action.value = ActionState(busy = true)
        viewModelScope.launch {
            _action.value = try {
                block()
                val approvals = loadApprovals()
                _state.update { s -> s.copy(data = s.data?.copy(approvals = approvals)) }
                ActionState()
            } catch (e: IOException) {
                ActionState(error = approvalError(e))
            }
        }
    }
}

fun approvalError(e: IOException): String = when ((e as? ApiException)?.code) {
    401 -> "GitLab не разрешил это действие: нет права одобрять этот MR или токен недействителен"
    403 -> "Недостаточно прав: проверьте, что у токена есть scope api"
    409 -> "В MR появились новые коммиты. Обновите экран и просмотрите изменения ещё раз."
    else -> errorText(e)
}
