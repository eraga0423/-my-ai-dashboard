package dev.aidashboard.ui

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlJob
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.JobLog
import dev.aidashboard.data.PipelineStage
import dev.aidashboard.data.isCiActive
import dev.aidashboard.data.parseJobLog
import dev.aidashboard.data.pipelineStages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** [complete] — false, если задач слишком много и показаны не все. */
data class PipelineDetails(val pipeline: GlPipeline, val stages: List<PipelineStage>, val complete: Boolean)

fun pipelineViewModel(repository: GitLabRepository, project: String, id: Long) =
    PollingViewModel(active = { isCiActive(it.pipeline.status) }) {
        coroutineScope {
            val pipeline = async { repository.read { pipeline(it, project, id) } }
            val jobs = async { repository.read { pipelineJobs(it, project, id, triggers = false) } }
            val triggers = async { repository.read { pipelineJobs(it, project, id, triggers = true) } }
            PipelineDetails(
                pipeline.await(),
                pipelineStages(jobs.await().first, triggers.await().first),
                complete = jobs.await().second && triggers.await().second,
            )
        }
    }

data class JobDetails(val job: GlJob, val log: JobLog?, val logError: String?)

/** Статус запрашивается раньше лога: у завершённой задачи лог тогда точно полный. */
fun jobViewModel(repository: GitLabRepository, project: String, id: Long) =
    PollingViewModel(active = { isCiActive(it.job.status) }) {
        val job = repository.read { job(it, project, id) }
        try {
            val log = if (job.startedAt == null) null else repository.read { jobLog(it, project, id) }
            JobDetails(job, log?.let { withContext(Dispatchers.Default) { parseJobLog(it.text, it.skipped) } }, null)
        } catch (e: ApiException) {
            // Логи бывают закрыты, хотя сама задача видна.
            JobDetails(job, null, errorText(e))
        }
    }
