package dev.aidashboard.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Backend может добавлять поля и присылать null там, где у модели есть значение по умолчанию. */
val HarnessJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class LoginResponse(
    @SerialName("access_token") val accessToken: String,
    val username: String,
)

@Serializable
data class TasksResponse(
    val tasks: List<TaskSummary> = emptyList(),
    val scheduler: Scheduler? = null,
)

@Serializable
data class Scheduler(@SerialName("timer_active") val timerActive: Boolean? = null)

@Serializable
data class TaskSummary(
    val id: String,
    val title: String? = null,
    val status: String = "QUEUED",
    val iteration: Int = 0,
    @SerialName("questions_count") val questionsCount: Int = 0,
    @SerialName("approval_requests_count") val approvalRequestsCount: Int = 0,
    @SerialName("retry_at") val retryAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("active_process") val activeProcess: Boolean = false,
    val runner: String? = null,
    @SerialName("latest_summary") val latestSummary: String? = null,
    @SerialName("tests_summary") val testsSummary: TestsSummary? = null,
    @SerialName("merge_requests") val mergeRequests: List<MergeRequest> = emptyList(),
)

@Serializable
data class TestsSummary(
    val pass: Int = 0,
    val fail: Int = 0,
    val skip: Int = 0,
    @SerialName("not_run") val notRun: Int = 0,
    val total: Int = 0,
)

@Serializable
data class MergeRequest(
    val repo: String = "",
    @SerialName("source_branch") val sourceBranch: String = "",
    @SerialName("target_branch") val targetBranch: String = "",
    val iid: Int? = null,
    val url: String? = null,
    val title: String? = null,
    val status: String = "",
    val error: String? = null,
)

@Serializable
data class TaskDetail(
    val id: String,
    val title: String? = null,
    val status: String = "QUEUED",
    val iteration: Int = 0,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("retry_at") val retryAt: String? = null,
    @SerialName("active_process") val activeProcess: Boolean = false,
    val runner: String? = null,
    val model: String? = null,
    val questions: List<Question> = emptyList(),
    @SerialName("approval_requests") val approvalRequests: List<JsonElement> = emptyList(),
    @SerialName("merge_requests") val mergeRequests: List<MergeRequest> = emptyList(),
    val overview: Overview? = null,
)

@Serializable
data class Question(
    val id: String,
    val question: String = "",
    val reason: String? = null,
    val options: JsonElement? = null,
    val recommendation: String? = null,
    val answered: Boolean = false,
    val pending: Boolean = false,
    @SerialName("answer_data") val answerData: AnswerData? = null,
)

@Serializable
data class AnswerData(val answer: String = "")

@Serializable
data class Overview(
    val summary: String? = null,
    @SerialName("next_step") val nextStep: String? = null,
    @SerialName("completed_latest") val completedLatest: List<String> = emptyList(),
    val remaining: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    @SerialName("changed_files") val changedFiles: List<String> = emptyList(),
    @SerialName("tests_summary") val testsSummary: TestsSummary? = null,
    val timeline: List<TimelineEntry> = emptyList(),
)

@Serializable
data class TimelineEntry(
    val name: String = "",
    val number: Int? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val runner: String? = null,
    val status: String? = null,
    val summary: String? = null,
)

private fun JsonElement.asText(): String =
    (this as? JsonPrimitive)?.contentOrNull ?: toString()

/** Варианты ответа приходят списком строк или объектом «ключ: описание». */
fun Question.optionLines(): List<String> = when (val o = options) {
    is kotlinx.serialization.json.JsonArray -> o.map { it.asText() }
    is JsonObject -> o.map { (key, value) -> "$key: ${value.asText()}" }
    else -> emptyList()
}

data class ApprovalText(val title: String, val details: String?, val command: String?)

/** Запрос согласования приходит строкой или объектом с произвольными полями. */
fun JsonElement.toApprovalText(): ApprovalText {
    val obj = this as? JsonObject ?: return ApprovalText(asText(), null, null)
    fun field(name: String) = (obj[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    val action = field("action")
    return ApprovalText(
        title = action ?: field("reason") ?: field("summary") ?: field("id") ?: "Запрос на одобрение",
        details = if (action != null) field("reason") else null,
        command = field("command"),
    )
}
