package dev.aidashboard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.DataException
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlApprovals
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlDiscussion
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlPosition
import dev.aidashboard.data.MergeRequestBody
import dev.aidashboard.data.Session
import dev.aidashboard.data.UpdateMergeRequest
import dev.aidashboard.data.isCiActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class MrDetails(val mr: GlMergeRequest, val approvals: GlApprovals?)

/** Условия слияния, только что полученные от GitLab. Пользователь подтверждает именно их. */
data class MergePlan(
    val mr: GlMergeRequest,
    /** null — правила проекта не дают менять squash. */
    val squashChoice: Boolean?,
    val squash: Boolean,
) {
    val pipelineRunning: Boolean get() = mr.pipeline?.let { isCiActive(it.status) } == true

    /** Проект не даёт слить MR раньше, чем закончится пайплайн. */
    val mustWait: Boolean get() = mr.mergeStatus == "ci_still_running"
}

/** Почему MR нельзя слить; null — можно предложить слияние. */
fun mergeBlock(mr: GlMergeRequest): String? = when {
    mr.state != "opened" -> "MR уже не открыт"
    mr.sha == null -> "GitLab не сообщил версию MR"
    mr.user?.canMerge != true -> "У вас нет права сливать этот MR"
    mr.mergeStatus in CHECKING -> "GitLab ещё проверяет, можно ли слить MR. Повторите через несколько секунд."
    mr.mergeStatus == "mergeable" || mr.mergeStatus == "ci_still_running" -> null
    else -> "Слить нельзя: " + (mr.mergeStatus?.let { mergeStatus(it).first } ?: "GitLab не сообщил состояние")
}

private val CHECKING = setOf("checking", "unchecked", "preparing", "approvals_syncing")

private val DRAFT = Regex("""^\s*(?:draft:|\[draft]|\(draft\))\s*""", RegexOption.IGNORE_CASE)

fun withoutDraft(title: String): String = generateSequence(title) { it.replace(DRAFT, "") }
    .zipWithNext().first { (before, after) -> before == after }.first

/**
 * MR обновляется только по команде пользователя: одобрение, слияние и комментарии к строкам относятся
 * к версии, которая была на экране, а не к незаметно подгруженной.
 */
class MrViewModel(
    private val repository: GitLabRepository,
    private val project: String,
    private val iid: Long,
) : ViewModel() {
    private val _state = MutableStateFlow(LoadState<MrDetails>())
    val state: StateFlow<LoadState<MrDetails>> = _state

    /** Действия с самим MR. */
    val action = WriteAction(viewModelScope)

    /** Комментарии: их ошибки показываются рядом с текстом, а не с кнопкой слияния. */
    val talk = WriteAction(viewModelScope)

    private val _plan = MutableStateFlow<MergePlan?>(null)
    val plan: StateFlow<MergePlan?> = _plan

    val commits = PagedLoader(viewModelScope, GlCommit::id) { page ->
        repository.read { mrCommits(it, project, iid, page) }
    }
    val diffs = PagedLoader(viewModelScope, FileDiff::path) { page ->
        repository.read { mrDiffs(it, project, iid, page) }.parsed()
    }
    val pipelines = PagedLoader(viewModelScope, GlPipeline::id) { page ->
        repository.read { mrPipelines(it, project, iid, page) }
    }
    val discussions = PagedLoader(viewModelScope, GlDiscussion::id) { page ->
        repository.read { discussions(it, project, iid, page) }
    }

    init {
        viewModelScope.launch { load() }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        action.clearError()
        viewModelScope.launch { reload() }
    }

    fun approve(sha: String) = action.run(::approvalError) {
        repository.write { approve(it, project, iid, sha) }
        updateApprovals()
    }

    fun unapprove() = action.run {
        repository.write { unapprove(it, project, iid) }
        updateApprovals()
    }

    /** Перечитывает MR и только потом предлагает подтвердить слияние. */
    fun prepareMerge(shown: GlMergeRequest) = action.run {
        val fresh = freshMr()
        checkVersion(shown, fresh)
        mergeBlock(fresh)?.let { throw DataException(it) }
        val option = repository.read { project(it, project) }.squashOption
        _plan.value = MergePlan(
            mr = fresh,
            squashChoice = if (option == "always" || option == "never") null else fresh.squash,
            squash = option == "always" || (option != "never" && fresh.squash),
        )
    }

    fun dismissMerge() {
        _plan.value = null
    }

    fun merge(plan: MergePlan, squash: Boolean, removeBranch: Boolean, wait: Boolean) {
        _plan.value = null
        action.run(::mergeError) {
            // Диалог мог быть открыт долго: SHA проверит и сам GitLab, а пайплайн и условия — только мы.
            val fresh = freshMr()
            checkVersion(plan.mr, fresh)
            mergeBlock(fresh)?.let { throw DataException(it) }
            if (fresh.pipeline?.id != plan.mr.pipeline?.id || fresh.pipeline?.status != plan.mr.pipeline?.status ||
                fresh.mergeStatus != plan.mr.mergeStatus || fresh.targetBranch != plan.mr.targetBranch
            ) {
                throw DataException("Пока вы подтверждали, состояние MR изменилось. Проверьте его и повторите.")
            }
            val auto = true.takeIf { wait }
            val body = MergeRequestBody(fresh.sha.orEmpty(), squash, removeBranch, auto, auto)
            repository.write { merge(it, project, iid, body) }
            reload()
        }
    }

    fun cancelAutoMerge() = change { cancelAutoMerge(it, project, iid) }

    fun close() = change { updateMergeRequest(it, project, iid, UpdateMergeRequest(stateEvent = "close")) }

    fun reopen() = change { updateMergeRequest(it, project, iid, UpdateMergeRequest(stateEvent = "reopen")) }

    fun markReady() = action.run {
        // Название берётся свежим, чтобы не вернуть старое, если его успели поменять.
        val title = withoutDraft(repository.read { mergeRequest(it, project, iid) }.title)
        repository.write { updateMergeRequest(it, project, iid, UpdateMergeRequest(title = title)) }
        reload()
    }

    /** [position] — место в показанной версии; если MR с тех пор изменился, комментарий не отправляется. */
    fun comment(text: String, position: GlPosition?) = talk.run {
        if (position != null) {
            val now = repository.read { mergeRequest(it, project, iid) }.diffRefs
            if (now != position.refs) {
                throw DataException("В MR появились новые коммиты, строка могла сместиться. Обновите экран и выберите её снова.")
            }
        }
        writeNote { startDiscussion(it, project, iid, text, position) }
    }

    fun reply(discussion: String, text: String) = talk.run {
        writeNote { reply(it, project, iid, discussion, text) }
    }

    fun resolve(discussion: String, resolved: Boolean) = talk.run {
        writeNote { resolve(it, project, iid, discussion, resolved) }
    }

    /** Список обновляется и после ошибки: при обрыве связи комментарий мог всё же появиться. */
    private suspend fun writeNote(block: suspend GitLabApi.(Session) -> Unit) = try {
        repository.write(block)
    } finally {
        discussions.refresh()
    }

    private fun change(block: suspend GitLabApi.(Session) -> Unit) = action.run {
        repository.write(block)
        reload()
    }

    /** После новых коммитов GitLab пересчитывает возможность слияния несколько секунд. */
    private suspend fun freshMr(): GlMergeRequest {
        var mr = repository.read { mergeRequest(it, project, iid) }
        repeat(CHECK_ATTEMPTS) {
            if (mr.mergeStatus !in CHECKING) return mr
            delay(CHECK_DELAY_MS)
            mr = repository.read { mergeRequest(it, project, iid) }
        }
        return mr
    }

    private fun checkVersion(shown: GlMergeRequest, fresh: GlMergeRequest) {
        if (fresh.sha != shown.sha) {
            throw DataException("В MR появились новые коммиты. Обновите экран и просмотрите изменения ещё раз.")
        }
    }

    private suspend fun reload() {
        _state.update { it.copy(refreshing = true) }
        // Сначала версия MR, потом изменения: иначе можно одобрить то, чего не было на экране.
        load()
        listOf(commits, diffs, pipelines, discussions).filter { it.state.value.loaded }.forEach { it.refresh() }
    }

    private suspend fun load() {
        try {
            val mr = repository.read { mergeRequest(it, project, iid) }
            _state.value = LoadState(MrDetails(mr, loadApprovals()))
        } catch (e: IOException) {
            _state.update { it.copy(error = errorText(e), refreshing = false) }
        }
    }

    private suspend fun updateApprovals() {
        // Само действие уже выполнено, поэтому неудачное обновление — не его ошибка.
        try {
            val approvals = loadApprovals()
            _state.update { s -> s.copy(data = s.data?.copy(approvals = approvals)) }
        } catch (e: IOException) {
            _state.update { it.copy(error = errorText(e)) }
        }
    }

    private suspend fun loadApprovals(): GlApprovals? = try {
        repository.read { approvals(it, project, iid) }
    } catch (e: ApiException) {
        // Сведения об одобрениях бывают закрыты, сам MR при этом читается.
        if (e.code == 403 || e.code == 404) null else throw e
    }

    private companion object {
        const val CHECK_ATTEMPTS = 4
        const val CHECK_DELAY_MS = 1_500L
    }
}

fun mergeError(e: IOException): String = when ((e as? ApiException)?.code) {
    405, 422 -> "GitLab не смог слить MR: условия изменились или мешают правила проекта. Обновите экран."
    409 -> approvalError(e)
    else -> writeError(e)
}
