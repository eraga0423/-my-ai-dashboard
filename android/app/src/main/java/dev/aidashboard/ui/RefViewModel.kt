package dev.aidashboard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.CommitCount
import dev.aidashboard.data.DataException
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlProject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.OffsetDateTime

/** Сравнение двух зафиксированных коммитов: [ahead] есть только у ветки, [behind] — только у основы. */
data class Comparison(
    val base: String,
    val baseCommit: GlCommit,
    val mergeBase: GlCommit?,
    val ahead: CommitCount,
    val behind: CommitCount,
)

/**
 * Снимок ветки или тега. Все вкладки читают коммиты по SHA из снимка, поэтому их данные
 * относятся к одной версии, даже если в ветку в это время отправили новые коммиты.
 */
class RefDetails(
    val project: GlProject,
    val name: String,
    /** false — это тег или коммит. */
    val branch: Boolean,
    val head: GlCommit,
    /** null — GitLab не разрешил читать MR проекта. */
    val mergeRequests: List<GlMergeRequest>?,
    /** null — основа не выбрана или сравнение не удалось, причина в [compareError]. */
    val comparison: Comparison?,
    val compareError: String?,
    val fetchedAt: String,
    val history: PagedLoader<GlCommit>,
    val ahead: PagedLoader<GlCommit>?,
    val behind: PagedLoader<GlCommit>?,
    val diffs: PagedLoader<FileDiff>?,
)

/**
 * [ref] — точное имя, если [exact], иначе путь из ссылки, где за именем может идти файл.
 * [linkBase] — основа из ссылки на сравнение, она не запоминается для проекта.
 */
class RefViewModel(
    private val repository: GitLabRepository,
    private val project: String,
    private val ref: String,
    private val exact: Boolean,
    private var linkBase: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(LoadState<RefDetails>())
    val state: StateFlow<LoadState<RefDetails>> = _state
    private var name = ref.takeIf { exact }
    private var job: Job? = null

    val action = WriteAction(viewModelScope)
    val branches = branchLoader(viewModelScope, repository, project)
    val pipelines = PagedLoader(viewModelScope, GlPipeline::id) { page ->
        repository.read { pipelines(it, project, resolve(), null, page) }
    }

    init {
        load()
    }

    fun refresh() {
        load()
        if (pipelines.state.value.loaded) pipelines.refresh()
    }

    fun runPipeline() = action.run {
        val name = resolve()
        repository.write { runPipeline(it, project, name) }
        pipelines.refresh()
    }

    fun chooseBase(branch: String) {
        val details = _state.value.data ?: return
        linkBase = null
        repository.compareBases[details.project.id] = branch
        load()
    }

    private suspend fun resolve(): String =
        name ?: repository.read { resolveRef(it, project, ref) }.also { name = it }

    private fun load() {
        job?.cancel()
        _state.update { it.copy(refreshing = it.data != null) }
        job = viewModelScope.launch {
            try {
                _state.value = LoadState(details())
            } catch (e: IOException) {
                _state.update { it.copy(error = errorText(e), refreshing = false) }
            }
        }
    }

    private suspend fun details(): RefDetails = coroutineScope {
        val name = resolve()
        val head = async { repository.read { commit(it, project, name) } }
        val info = async { repository.read { project(it, project) } }
        val mrs = async { mergeRequests(name) }
        val branch = async { repository.read { isBranch(it, project, name) } }
        val base = linkBase ?: repository.compareBases[info.await().id] ?: info.await().defaultBranch
        val headId = head.await().id
        var error: String? = null
        val comparison = try {
            if (base == null) throw DataException("GitLab не сообщил основную ветку проекта. Выберите ветку для сравнения.")
            compare(base, headId)
        } catch (e: IOException) {
            // Сама ветка при этом читается, поэтому ошибка относится только к сравнению.
            val missing = e is ApiException && e.code == 404
            error = if (missing) "Ветка «$base» не найдена. Выберите другую ветку для сравнения." else errorText(e)
            null
        }
        RefDetails(
            project = info.await(),
            name = name,
            branch = branch.await(),
            head = head.await(),
            mergeRequests = mrs.await(),
            comparison = comparison,
            compareError = error,
            fetchedAt = OffsetDateTime.now().toString(),
            history = PagedLoader(viewModelScope, GlCommit::id) { page ->
                repository.read { projectCommits(it, project, headId, page) }
            },
            ahead = comparison?.let { commits(it.baseCommit.id, headId) },
            behind = comparison?.let { commits(headId, it.baseCommit.id) },
            diffs = comparison?.let { diffs(it, headId) },
        )
    }

    private suspend fun compare(base: String, head: String): Comparison = coroutineScope {
        val baseCommit = repository.read { commit(it, project, base) }
        val mergeBase = async { repository.read { mergeBase(it, project, baseCommit.id, head) } }
        val ahead = async { repository.read { countCommits(it, project, baseCommit.id, head) } }
        val behind = async { repository.read { countCommits(it, project, head, baseCommit.id) } }
        Comparison(base, baseCommit, mergeBase.await(), ahead.await(), behind.await())
    }

    private suspend fun mergeRequests(branch: String): List<GlMergeRequest>? = try {
        repository.read { openMergeRequestsFrom(it, project, branch) }
    } catch (e: ApiException) {
        // MR в проекте могут быть отключены или закрыты для пользователя.
        if (e.code == 403 || e.code == 404) null else throw e
    }

    private fun commits(from: String, to: String) = PagedLoader(viewModelScope, GlCommit::id) { page ->
        repository.read { commitsBetween(it, project, from, to, page) }
    }

    private fun diffs(comparison: Comparison, head: String) = PagedLoader(viewModelScope, FileDiff::path) {
        if (comparison.mergeBase == null) throw DataException("У веток нет общей истории, изменения сравнить нельзя")
        repository.read { compareDiffs(it, project, comparison.baseCommit.id, head) }.parsed()
    }
}
