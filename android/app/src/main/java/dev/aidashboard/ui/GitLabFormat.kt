package dev.aidashboard.ui

import dev.aidashboard.data.GlCommit
import java.time.DateTimeException
import java.time.OffsetDateTime

fun mergeStatus(status: String): Pair<String, Tone> = when (status) {
    "mergeable" -> "Можно сливать" to Tone.Green
    "not_approved" -> "Нужно одобрение" to Tone.Amber
    "conflict" -> "Конфликты" to Tone.Red
    "ci_must_pass" -> "Pipeline не пройден" to Tone.Red
    "ci_still_running" -> "Pipeline ещё идёт" to Tone.Blue
    "discussions_not_resolved" -> "Есть открытые обсуждения" to Tone.Amber
    "draft_status" -> "Черновик" to Tone.Gray
    "need_rebase" -> "Нужен rebase" to Tone.Amber
    "not_open" -> "MR не открыт" to Tone.Gray
    "commits_status" -> "В ветке нет новых коммитов" to Tone.Gray
    "merge_request_blocked" -> "Ждёт слияния другого MR" to Tone.Amber
    "merge_time" -> "Слияние разрешено позже" to Tone.Amber
    "status_checks_must_pass", "security_policy_pipeline_check" -> "Не пройдены внешние проверки" to Tone.Amber
    "security_policy_violations" -> "Нарушена политика безопасности" to Tone.Red
    "locked_paths", "locked_lfs_files" -> "Файлы заблокированы" to Tone.Amber
    "jira_association_missing" -> "Нужна ссылка на задачу Jira" to Tone.Amber
    "title_regex" -> "Название не по правилам проекта" to Tone.Amber
    "requested_changes" -> "Запрошены правки" to Tone.Amber
    "checking", "unchecked", "preparing", "approvals_syncing" -> "GitLab проверяет MR" to Tone.Gray
    else -> status to Tone.Gray
}

fun pipelineStatus(status: String): Pair<String, Tone> = when (status) {
    "success" -> "Pipeline пройден" to Tone.Green
    "failed" -> "Pipeline упал" to Tone.Red
    "running" -> "Pipeline идёт" to Tone.Blue
    "canceled" -> "Pipeline отменён" to Tone.Gray
    "skipped" -> "Pipeline пропущен" to Tone.Gray
    "manual" -> "Pipeline ждёт ручного запуска" to Tone.Amber
    "created", "pending", "preparing", "waiting_for_resource" -> "Pipeline в очереди" to Tone.Gray
    "scheduled" -> "Pipeline отложен" to Tone.Gray
    "canceling" -> "Pipeline отменяется" to Tone.Gray
    else -> "Pipeline: $status" to Tone.Gray
}

fun mrState(state: String): Pair<String, Tone> = when (state) {
    "opened" -> "Открыт" to Tone.Green
    "merged" -> "Слит" to Tone.Blue
    "closed" -> "Закрыт" to Tone.Red
    "locked" -> "Заблокирован" to Tone.Gray
    else -> state to Tone.Gray
}

fun jobStatus(status: String, allowFailure: Boolean): Pair<String, Tone> = when (status) {
    "success" -> "Пройдена" to Tone.Green
    "failed" -> if (allowFailure) "Упала, не блокирует" to Tone.Amber else "Упала" to Tone.Red
    "running" -> "Идёт" to Tone.Blue
    "pending" -> "Ждёт runner" to Tone.Gray
    "created", "preparing", "waiting_for_resource" -> "Ещё не началась" to Tone.Gray
    "scheduled" -> "Отложена" to Tone.Gray
    "manual" -> "Запускается вручную" to Tone.Gray
    "canceled" -> "Отменена" to Tone.Gray
    "canceling" -> "Отменяется" to Tone.Gray
    "skipped" -> "Пропущена" to Tone.Gray
    else -> status to Tone.Gray
}

fun failureReason(reason: String): String = when (reason) {
    "script_failure" -> "команда завершилась с ошибкой"
    "job_execution_timeout" -> "превышено время выполнения"
    "stuck_or_timeout_failure" -> "зависла или не дождалась runner"
    "runner_system_failure" -> "сбой runner"
    "missing_dependency_failure" -> "нет артефактов нужной задачи"
    "runner_unsupported" -> "runner не поддерживает задачу"
    "downstream_pipeline_creation_failed" -> "не удалось создать связанный пайплайн"
    else -> reason
}

fun pipelineSource(source: String): String = when (source) {
    "push" -> "push"
    "web" -> "запущен вручную"
    "schedule" -> "по расписанию"
    "merge_request_event" -> "для MR"
    "api", "trigger" -> "через API"
    "pipeline", "parent_pipeline" -> "из другого пайплайна"
    else -> source
}

fun formatDuration(seconds: Double): String {
    val total = seconds.toLong()
    return when {
        total < 60 -> "$total с"
        total < 3600 -> "${total / 60} мин ${total % 60} с"
        else -> "${total / 3600} ч ${total % 3600 / 60} мин"
    }
}

fun divergence(comparison: Comparison): Pair<String, Tone> {
    val ahead = comparison.ahead.value > 0
    val behind = comparison.behind.value > 0
    return when {
        ahead && behind -> "Разошлись" to Tone.Amber
        ahead -> "Впереди" to Tone.Blue
        behind -> "Отстаёт" to Tone.Amber
        else -> "Совпадает" to Tone.Green
    }
}

/** GitLab тоже считает ветку устаревшей через три месяца без коммитов. */
fun isStale(lastCommit: String?, now: OffsetDateTime = OffsetDateTime.now()): Boolean = try {
    lastCommit != null && OffsetDateTime.parse(lastCommit).isBefore(now.minusMonths(3))
} catch (_: DateTimeException) {
    false
}

fun GlCommit.short(): String = shortId.ifEmpty { id.take(8) }
