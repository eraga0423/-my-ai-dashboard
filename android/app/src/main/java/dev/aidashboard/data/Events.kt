package dev.aidashboard.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime

enum class EventSource { Harness, GitLab }

enum class EventKind { Done, Failed, Waiting, Review, PipelinePassed, PipelineFailed, PipelineOther, Merged, Closed }

/** [at] — когда приложение заметило изменение: точное время GitLab и Harness сообщают не всегда. */
@Serializable
data class AppEvent(
    val id: String,
    val at: String,
    val source: EventSource,
    val kind: EventKind,
    val title: String,
    val text: String,
    val task: String? = null,
    val project: String? = null,
    val iid: Long? = null,
    val read: Boolean = false,
)

@Serializable
data class TaskMark(val status: String, val iteration: Int, val questions: Int, val approvals: Int)

@Serializable
data class MrMark(val project: Long, val iid: Long, val state: String, val pipeline: Long? = null, val pipelineStatus: String? = null)

/** Последнее известное состояние. [account] не даёт сравнить данные двух разных аккаунтов. */
@Serializable
data class HarnessMarks(val account: String, val tasks: Map<String, TaskMark>)

@Serializable
data class GitLabMarks(val account: String, val reviews: Set<String>, val mrs: Map<String, MrMark>)

@Serializable
data class EventLog(
    val events: List<AppEvent> = emptyList(),
    val harness: HarnessMarks? = null,
    val gitLab: GitLabMarks? = null,
)

private val DONE = setOf("READY_FOR_REVIEW", "COMPLETED", "NO_PROGRESS")
private val FAILED = setOf("ERROR", "RETRY_LIMIT", "ITERATION_LIMIT")
private val WAITING = setOf("WAITING_FOR_ANSWERS", "WAITING_FOR_APPROVAL", "RATE_LIMITED")

fun TaskSummary.mark() = TaskMark(status, iteration, questionsCount, approvalRequestsCount)

/** [statusLabel] — подпись статуса. Обычная работа (очередь, выполнение) событием не считается. */
fun taskEvents(
    old: Map<String, TaskMark>,
    tasks: List<TaskSummary>,
    now: String,
    statusLabel: (String) -> String,
): List<AppEvent> = tasks.mapNotNull { task ->
    val before = old[task.id]
    val after = task.mark()
    val kind = when (after.status) {
        in DONE -> EventKind.Done
        in FAILED -> EventKind.Failed
        in WAITING -> EventKind.Waiting
        else -> null
    }
    val asked = after.questions > (before?.questions ?: 0) || after.approvals > (before?.approvals ?: 0)
    // Новая итерация с тем же итогом — это тоже новый результат.
    val changed = before == null || before.status != after.status || before.iteration != after.iteration
    if (!(kind != null && changed) && !asked) return@mapNotNull null
    AppEvent(
        id = "task:${task.id}:${after.status}:${after.iteration}:${after.questions}:${after.approvals}:$now",
        at = now,
        source = EventSource.Harness,
        kind = if (asked) EventKind.Waiting else kind ?: EventKind.Waiting,
        title = task.title?.takeIf { it.isNotBlank() } ?: task.id,
        text = listOfNotNull(
            statusLabel(after.status),
            "вопросов: ${after.questions}".takeIf { after.questions > 0 },
            "согласований: ${after.approvals}".takeIf { after.approvals > 0 },
        ).joinToString(" · "),
        task = task.id,
    )
}

fun GlMergeRequest.mark() = MrMark(projectId, iid, state, pipeline?.id, pipeline?.status)

fun reviewEvent(mr: GlMergeRequest, now: String) =
    mrEvent(mr, now, EventKind.Review, "Ждёт вашего ревью", "review")

/** Без прежнего состояния событий нет: неизвестно, что изменилось. */
fun mrEvents(old: MrMark?, mr: GlMergeRequest, now: String): List<AppEvent> = buildList {
    if (old == null) return@buildList
    val new = mr.mark()
    if (new.state != old.state) {
        if (new.state == "merged") add(mrEvent(mr, now, EventKind.Merged, "MR слит", "merged"))
        if (new.state == "closed") add(mrEvent(mr, now, EventKind.Closed, "MR закрыт без слияния", "closed"))
    }
    val status = new.pipelineStatus ?: return@buildList
    if (new.pipeline == old.pipeline && status == old.pipelineStatus) return@buildList
    val (kind, text) = when (status) {
        "success" -> EventKind.PipelinePassed to "Пайплайн пройден"
        "failed" -> EventKind.PipelineFailed to "Пайплайн упал"
        "canceled" -> EventKind.PipelineOther to "Пайплайн отменён"
        "manual" -> EventKind.PipelineOther to "Пайплайн ждёт ручного запуска"
        else -> return@buildList
    }
    add(mrEvent(mr, now, kind, "$text · #${new.pipeline}", "pipeline:${new.pipeline}:$status"))
}

private fun mrEvent(mr: GlMergeRequest, now: String, kind: EventKind, text: String, what: String) = AppEvent(
    id = "mr:${mr.projectId}!${mr.iid}:$what:$now",
    at = now,
    source = EventSource.GitLab,
    kind = kind,
    title = mr.title,
    text = "$text · ${mr.references?.full?.ifBlank { null } ?: "!${mr.iid}"}",
    project = "${mr.projectId}",
    iid = mr.iid,
)

/** Свежие события впереди; старые удаляются, чтобы список не рос бесконечно. */
fun EventLog.plus(new: List<AppEvent>): EventLog = copy(events = (new + events).take(MAX_EVENTS))

private const val MAX_EVENTS = 200

data class EventsState(
    val events: List<AppEvent> = emptyList(),
    val checkedAt: String? = null,
    val checking: Boolean = false,
    val errors: Map<EventSource, IOException> = emptyMap(),
) {
    val unread: Int get() = events.count { !it.read }
}

/**
 * Замечает изменения, сравнивая новое состояние задач и MR с сохранённым. Проверку вызывает открытое
 * приложение, а в фоне — WorkManager. Первая проверка только запоминает состояние.
 */
class Events(
    private val harness: Repository,
    private val gitLab: GitLabRepository,
    private val file: File,
    private val statusLabel: (String) -> String,
) {
    private val _state = MutableStateFlow(EventsState())
    val state: StateFlow<EventsState> = _state

    /** Проверка долгая, поэтому у неё своя блокировка: отметка «прочитано» её не ждёт. */
    private val checking = Mutex()
    private val editing = Mutex()
    private var log: EventLog? = null

    /** Возвращает события, найденные этой проверкой. */
    suspend fun check(): List<AppEvent> = checking.withLock {
        val known = change { it }.events.map { it.id }.toSet()
        _state.update { it.copy(checking = true) }
        try {
            val errors = mutableMapOf<EventSource, IOException>()
            // Источники независимы: недоступный Harness не должен скрывать события GitLab.
            val tasks = try {
                checkHarness()
            } catch (e: IOException) {
                errors[EventSource.Harness] = e
                emptyList()
            }
            try {
                checkGitLab(tasks)
            } catch (e: IOException) {
                errors[EventSource.GitLab] = e
            }
            _state.update { it.copy(checkedAt = now(), errors = errors) }
            change { it }.events.filter { it.id !in known }
        } finally {
            _state.update { it.copy(checking = false) }
        }
    }

    suspend fun find(id: String): AppEvent? = change { it }.events.find { it.id == id }

    suspend fun markRead(id: String) = change { log ->
        log.copy(events = log.events.map { if (it.id == id) it.copy(read = true) else it })
    }

    suspend fun markAllRead() = change { log -> log.copy(events = log.events.map { it.copy(read = true) }) }

    /** После выхода на устройстве не остаётся ни событий, ни сохранённого состояния этого аккаунта. */
    suspend fun forget(source: EventSource) = change { it.without(source) }

    private suspend fun checkHarness(): List<TaskSummary> {
        val session = harness.session.value ?: return emptyList()
        val tasks = harness.tasks().tasks
        val marks = HarnessMarks(session.account(), tasks.associate { it.id to it.mark() })
        change { log ->
            // Пока шёл запрос, пользователь мог выйти: тогда сохранять уже нечего.
            if (harness.session.value != session) return@change log
            val old = log.harness?.takeIf { it.account == marks.account }
                ?: return@change log.without(EventSource.Harness).copy(harness = marks)
            log.copy(harness = marks).plus(taskEvents(old.tasks, tasks, now(), statusLabel))
        }
        return tasks
    }

    private suspend fun checkGitLab(tasks: List<TaskSummary>) {
        val session = gitLab.session.value ?: return
        val account = session.account()
        val known = change { it }.gitLab?.takeIf { it.account == account }
        val (reviews, complete) = gitLab.read { reviewQueue(it) }
        val mine = gitLab.read { mergeRequests(it, MrFilter.Mine, 1) }.items
        val watched = watchedMrs(tasks, mine, session.server, known?.mrs.orEmpty())
        val fetched = coroutineScope {
            watched.entries.take(MAX_WATCHED)
                .map { (key, target) -> async { key to mergeRequestOrNull(target) } }
                .awaitAll()
        }.toMap()
        change { log ->
            if (gitLab.session.value != session) return@change log
            val now = now()
            val old = log.gitLab?.takeIf { it.account == account }
            val reviewKeys = reviews.map { it.reviewKey() }.toSet()
            val kept = old?.mrs.orEmpty().filter { (key, mark) ->
                if (key in fetched) false else key in watched || mark.state == "merged"
            }
            val marks = GitLabMarks(
                account = account,
                // Если очередь загружена не целиком, прежние MR могли просто не поместиться.
                reviews = if (complete) reviewKeys else reviewKeys + old?.reviews.orEmpty(),
                mrs = kept + fetched.mapNotNull { (key, mr) -> mr?.let { key to it.mark() } },
            )
            if (old == null) return@change log.without(EventSource.GitLab).copy(gitLab = marks)
            val events = reviews.filter { it.reviewKey() !in old.reviews }.map { reviewEvent(it, now) } +
                fetched.flatMap { (key, mr) -> mr?.let { mrEvents(old.mrs[key], it, now) }.orEmpty() }
            log.copy(gitLab = marks).plus(events)
        }
    }

    private suspend fun mergeRequestOrNull(target: GitLabTarget.MergeRequest): GlMergeRequest? = try {
        gitLab.read { mergeRequest(it, target.project, target.iid) }
    } catch (e: ApiException) {
        // MR удалён или к нему больше нет доступа: остальные события это не отменяет.
        if (e.code == 403 || e.code == 404) null else throw e
    }

    private fun GlMergeRequest.reviewKey() = "$projectId!$iid"

    private fun EventLog.without(source: EventSource): EventLog {
        val rest = copy(events = events.filter { it.source != source })
        return if (source == EventSource.Harness) rest.copy(harness = null) else rest.copy(gitLab = null)
    }

    // Не прерывается: иначе память и файл могли бы разойтись, если приложение свернули во время записи.
    private suspend fun change(block: (EventLog) -> EventLog): EventLog = withContext(NonCancellable) {
        editing.withLock {
            val old = log ?: read()
            val new = block(old)
            log = new
            _state.update { it.copy(events = new.events) }
            if (new != old) write(new)
            new
        }
    }

    private suspend fun read(): EventLog = withContext(Dispatchers.IO) {
        try {
            HarnessJson.decodeFromString(EventLog.serializer(), file.readText())
        } catch (_: IOException) {
            EventLog()
        } catch (_: SerializationException) {
            EventLog()
        }
    }

    private suspend fun write(log: EventLog) = withContext(Dispatchers.IO) {
        try {
            // Запись через временный файл: прерванная запись не испортит прежний список.
            val temp = File(file.path + ".tmp")
            temp.writeText(HarnessJson.encodeToString(EventLog.serializer(), log))
            temp.renameTo(file)
        } catch (_: IOException) {
            // Список остаётся в памяти и сохранится при следующем изменении.
        }
    }

    private fun now() = OffsetDateTime.now().toString()

    private fun Session.account() = "$username@$server"

    private companion object {
        const val MAX_WATCHED = 15
    }
}

/**
 * Какие MR проверить, самые важные впереди: пропавшие из списка открытых (их слили или закрыли),
 * затем MR задач Harness и свои открытые. Слитые больше не меняются и не проверяются.
 */
fun watchedMrs(
    tasks: List<TaskSummary>,
    mine: List<GlMergeRequest>,
    server: String,
    known: Map<String, MrMark>,
): Map<String, GitLabTarget.MergeRequest> {
    val current = linkedMapOf<String, GitLabTarget.MergeRequest>()
    tasks.sortedByDescending { it.updatedAt.orEmpty() }.flatMap { it.mergeRequests }.forEach { mr ->
        val key = mrKey(mr.url) ?: return@forEach
        mr.target(server)?.let { current["$key"] = it }
    }
    mine.forEach { mr ->
        mrKey(mr.webUrl)?.let { current["$it"] = GitLabTarget.MergeRequest("${mr.projectId}", mr.iid) }
    }
    val gone = known.filter { (key, mark) -> key !in current && mark.state == "opened" }
        .mapValues { (_, mark) -> GitLabTarget.MergeRequest("${mark.project}", mark.iid) }
    val (closed, open) = current.entries.filter { known[it.key]?.state != "merged" }
        .partition { known[it.key]?.state == "closed" }
    return gone + (open + closed).associate { it.key to it.value }
}
