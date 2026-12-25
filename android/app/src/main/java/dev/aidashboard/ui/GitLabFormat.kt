package dev.aidashboard.ui

fun mergeStatus(status: String): Pair<String, Tone> = when (status) {
    "mergeable" -> "Можно сливать" to Tone.Green
    "not_approved" -> "Нужно одобрение" to Tone.Amber
    "conflict" -> "Конфликты" to Tone.Red
    "ci_must_pass" -> "Pipeline не пройден" to Tone.Red
    "ci_still_running" -> "Pipeline ещё идёт" to Tone.Blue
    "discussions_not_resolved" -> "Есть открытые обсуждения" to Tone.Amber
    "draft_status" -> "Черновик" to Tone.Gray
    "need_rebase" -> "Нужен rebase" to Tone.Amber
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
    else -> "Pipeline: $status" to Tone.Gray
}

fun mrState(state: String): Pair<String, Tone> = when (state) {
    "opened" -> "Открыт" to Tone.Green
    "merged" -> "Слит" to Tone.Blue
    "closed" -> "Закрыт" to Tone.Red
    "locked" -> "Заблокирован" to Tone.Gray
    else -> state to Tone.Gray
}
