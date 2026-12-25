package dev.aidashboard.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GlPipeline(
    val id: Long = 0,
    @SerialName("project_id") val projectId: Long? = null,
    val status: String = "",
    val ref: String? = null,
    val sha: String? = null,
    val source: String? = null,
    val name: String? = null,
    val user: GlUser? = null,
    val duration: Double? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("yaml_errors") val yamlErrors: String? = null,
    @SerialName("web_url") val webUrl: String? = null,
)

/** Задача CI или запуск другого пайплайна: GitLab описывает их почти одинаково. */
@Serializable
data class GlJob(
    val id: Long,
    val name: String = "",
    val stage: String = "",
    val status: String = "",
    @SerialName("allow_failure") val allowFailure: Boolean = false,
    @SerialName("failure_reason") val failureReason: String? = null,
    val duration: Double? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("web_url") val webUrl: String? = null,
    @SerialName("downstream_pipeline") val downstream: GlPipeline? = null,
    val ref: String? = null,
    val pipeline: GlPipeline? = null,
)

data class PipelineJob(val job: GlJob, val attempts: Int, val trigger: Boolean)

data class PipelineStage(val name: String, val jobs: List<PipelineJob>)

/**
 * Собирает этапы из всех попыток: показывается последняя, а порядок этапов задают самые ранние ID —
 * у перезапущенной задачи ID новый, и по нему одному этап оказался бы в конце.
 */
fun pipelineStages(jobs: List<GlJob>, triggers: List<GlJob>): List<PipelineStage> =
    (jobs.map { it to false } + triggers.map { it to true })
        .sortedBy { (job, _) -> job.id }
        .groupBy { (job, _) -> job.stage }
        .map { (stage, all) ->
            PipelineStage(
                stage,
                all.groupBy { (job, trigger) -> job.name to trigger }.values.map { attempts ->
                    val (job, trigger) = attempts.last()
                    PipelineJob(job, attempts.size, trigger)
                },
            )
        }

private val FINISHED = setOf("success", "failed", "canceled", "skipped", "manual")

/** Статус ещё изменится без участия пользователя. */
fun isCiActive(status: String) = status.isNotEmpty() && status !in FINISHED

enum class CiAction { Run, Retry, Cancel }

/** Что GitLab позволяет сделать с задачей в таком состоянии. Права он проверяет сам при выполнении. */
fun jobActions(status: String): List<CiAction> = when (status) {
    "manual", "scheduled" -> listOf(CiAction.Run)
    "success", "failed", "canceled" -> listOf(CiAction.Retry)
    "created", "pending", "preparing", "waiting_for_resource", "running" -> listOf(CiAction.Cancel)
    else -> emptyList()
}

/** Повтор пайплайна перезапускает только упавшие и отменённые задачи. */
fun pipelineActions(status: String, stages: List<PipelineStage>): List<CiAction> = buildList {
    if (stages.any { stage -> stage.jobs.any { it.job.status == "failed" || it.job.status == "canceled" } }) {
        add(CiAction.Retry)
    }
    if (isCiActive(status) && status != "canceling") add(CiAction.Cancel)
}

private val MR_REF = Regex("""refs/merge-requests/(\d+)/.+""")

/** Пайплайны MR запускаются на служебных ref, которые ничего не говорят пользователю. */
fun refTitle(ref: String): String = MR_REF.matchEntire(ref)?.let { "MR !${it.groupValues[1]}" } ?: ref
