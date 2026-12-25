package dev.aidashboard.ui

import androidx.lifecycle.viewModelScope
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.CiAction
import dev.aidashboard.data.DataException
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlJob
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.JobLog
import dev.aidashboard.data.PipelineStage
import dev.aidashboard.data.isCiActive
import dev.aidashboard.data.jobActions
import dev.aidashboard.data.parseJobLog
import dev.aidashboard.data.pipelineActions
import dev.aidashboard.data.pipelineStages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** [complete] — false, если задач слишком много и показаны не все. */
data class PipelineDetails(val pipeline: GlPipeline, val stages: List<PipelineStage>, val complete: Boolean)

class PipelineViewModel(private val repository: GitLabRepository, private val project: String, private val id: Long) :
    PollingViewModel<PipelineDetails>(
        active = { isCiActive(it.pipeline.status) },
        load = { loadPipeline(repository, project, id) },
    ) {
    val action = WriteAction(viewModelScope)

    fun act(kind: CiAction) = action.run {
        val fresh = loadPipeline(repository, project, id)
        if (kind !in pipelineActions(fresh.pipeline.status, fresh.stages)) {
            reloadAfterAction()
            throw DataException("Состояние пайплайна изменилось, действие больше не нужно")
        }
        repository.write { if (kind == CiAction.Retry) retryPipeline(it, project, id) else cancelPipeline(it, project, id) }
        reloadAfterAction()
    }
}

private suspend fun loadPipeline(repository: GitLabRepository, project: String, id: Long) = coroutineScope {
    val pipeline = async { repository.read { pipeline(it, project, id) } }
    val jobs = async { repository.read { pipelineJobs(it, project, id, triggers = false) } }
    val triggers = async { repository.read { pipelineJobs(it, project, id, triggers = true) } }
    PipelineDetails(
        pipeline.await(),
        pipelineStages(jobs.await().first, triggers.await().first),
        complete = jobs.await().second && triggers.await().second,
    )
}

data class JobDetails(val job: GlJob, val log: JobLog?, val logError: String?)

class JobViewModel(private val repository: GitLabRepository, private val project: String, private val id: Long) :
    PollingViewModel<JobDetails>(
        active = { isCiActive(it.job.status) },
        load = { loadJob(repository, project, id) },
    ) {
    val action = WriteAction(viewModelScope)

    private val _created = MutableStateFlow<GlJob?>(null)

    /** Новая попытка: у неё свой ID и свой лог. */
    val created: StateFlow<GlJob?> = _created

    fun act(kind: CiAction) = action.run {
        val fresh = repository.read { job(it, project, id) }
        if (kind !in jobActions(fresh.status)) {
            reloadAfterAction()
            throw DataException("Состояние задачи изменилось, действие больше недоступно")
        }
        val result = repository.write { jobAction(it, project, id, kind) }
        if (result.id != id) _created.value = result
        reloadAfterAction()
    }

    fun openedCreated() {
        _created.value = null
    }
}

/** Статус запрашивается раньше лога: у завершённой задачи лог тогда точно полный. */
private suspend fun loadJob(repository: GitLabRepository, project: String, id: Long): JobDetails {
    val job = repository.read { job(it, project, id) }
    return try {
        val log = if (job.startedAt == null) null else repository.read { jobLog(it, project, id) }
        JobDetails(job, log?.let { withContext(Dispatchers.Default) { parseJobLog(it.text, it.skipped) } }, null)
    } catch (e: ApiException) {
        // Логи бывают закрыты, хотя сама задача видна.
        JobDetails(job, null, errorText(e))
    }
}
