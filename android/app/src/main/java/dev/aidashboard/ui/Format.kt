package dev.aidashboard.ui

import java.time.DateTimeException
import java.time.OffsetDateTime
import java.time.Year
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class Tone { Blue, Gray, Amber, Green, Red }

enum class TaskGroup(val title: String) {
    Attention("Требуют внимания"),
    Active("В работе"),
    Paused("На паузе"),
    Done("Готово"),
}

data class StatusMeta(val label: String, val tone: Tone, val group: TaskGroup)

/** Подписи и группы совпадают с веб-версией (frontend/src/utils.ts). */
fun statusMeta(status: String): StatusMeta = when (status) {
    "RUNNING" -> StatusMeta("Выполняется", Tone.Blue, TaskGroup.Active)
    "CONTINUE" -> StatusMeta("Продолжается", Tone.Blue, TaskGroup.Active)
    "QUEUED" -> StatusMeta("В очереди", Tone.Gray, TaskGroup.Paused)
    "WAITING_FOR_ANSWERS" -> StatusMeta("Ждёт ваших ответов", Tone.Amber, TaskGroup.Attention)
    "WAITING_FOR_APPROVAL" -> StatusMeta("Нужно согласование / среда", Tone.Amber, TaskGroup.Attention)
    "RATE_LIMITED" -> StatusMeta("Лимит ИИ", Tone.Amber, TaskGroup.Attention)
    "NO_PROGRESS" -> StatusMeta("Остановлена (готова к проверке)", Tone.Amber, TaskGroup.Done)
    "READY_FOR_REVIEW" -> StatusMeta("Готова к проверке", Tone.Green, TaskGroup.Done)
    "COMPLETED" -> StatusMeta("Завершено", Tone.Green, TaskGroup.Done)
    "ITERATION_LIMIT" -> StatusMeta("Достигнут лимит итераций", Tone.Red, TaskGroup.Paused)
    "RETRY_LIMIT" -> StatusMeta("Превышен лимит повторов", Tone.Red, TaskGroup.Attention)
    "ERROR" -> StatusMeta("Ошибка", Tone.Red, TaskGroup.Attention)
    else -> StatusMeta(status, Tone.Gray, TaskGroup.Paused)
}

fun runnerLabel(runner: String?): String = if (runner == "claude") "Claude Code" else "Codex"

private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM HH:mm")
private val OLD_DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

/** Год показывается, только если он не текущий. */
fun formatDate(iso: String?, zone: ZoneId = ZoneId.systemDefault(), year: Int = Year.now(zone).value): String {
    if (iso.isNullOrBlank()) return "—"
    return try {
        val date = OffsetDateTime.parse(iso).atZoneSameInstant(zone)
        date.format(if (date.year == year) DATE_FORMAT else OLD_DATE_FORMAT)
    } catch (_: DateTimeException) {
        iso
    }
}
