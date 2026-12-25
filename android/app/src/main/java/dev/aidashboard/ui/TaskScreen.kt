package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.MergeRequest
import dev.aidashboard.data.Question
import dev.aidashboard.data.TaskDetail
import dev.aidashboard.data.TimelineEntry
import dev.aidashboard.data.optionLines
import dev.aidashboard.data.toApprovalText

private const val MAX_TIMELINE = 10

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskScreen(
    viewModel: PollingViewModel<TaskDetail>,
    taskId: String,
    onBack: () -> Unit,
    onOpenGit: () -> Unit,
    /** Возвращает false, если ссылка не относится к подключённому GitLab. */
    onOpenMr: (url: String) -> Boolean,
    /** Состояние MR из GitLab; пусто, если GitLab не подключён. */
    mrStatus: @Composable (MergeRequest) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(taskId, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                actions = { TextButton(onClick = onOpenGit) { Text("Git") } },
            )
        },
    ) { padding ->
        PollingList(viewModel, padding) { task -> taskContent(task, onOpenMr, mrStatus) }
    }
}

private fun LazyListScope.taskContent(
    task: TaskDetail,
    onOpenMr: (String) -> Boolean,
    mrStatus: @Composable (MergeRequest) -> Unit,
) {
    item(key = "header") { Header(task) }

    val open = task.questions.filter { !it.answered }
    if (open.isNotEmpty()) {
        section("questions", "Вопросы к вам · ${open.size}") { open.separated { QuestionBlock(it) } }
    }
    if (task.approvalRequests.isNotEmpty()) {
        section("approvals", "Запросы на согласование · ${task.approvalRequests.size}") {
            task.approvalRequests.separated { raw ->
                val approval = raw.toApprovalText()
                Text(approval.title)
                approval.details?.let { Muted(it) }
                approval.command?.let {
                    Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    val overview = task.overview
    if (overview != null) {
        overview.summary?.takeIf { it.isNotBlank() }?.let { text ->
            section("summary", "Итог последней итерации") { Text(text) }
        }
        overview.nextStep?.takeIf { it.isNotBlank() }?.let { text ->
            section("next", "Следующий шаг") { Text(text) }
        }
        bullets("errors", "Ошибки", overview.errors)
    }
    if (task.mergeRequests.isNotEmpty()) {
        section("mrs", "Merge requests · ${task.mergeRequests.size}") {
            task.mergeRequests.separated { MergeRequestBlock(it, onOpenMr, mrStatus) }
        }
    }
    if (overview != null) {
        bullets("remaining", "Осталось", overview.remaining)
        bullets("completed", "Сделано", overview.completedLatest)
        bullets("files", "Изменённые файлы", overview.changedFiles)
        // Backend отдаёт итерации от новых к старым.
        val timeline = overview.timeline.take(MAX_TIMELINE)
        if (timeline.isNotEmpty()) {
            section("timeline", "Последние итерации") { timeline.separated { TimelineBlock(it) } }
        }
    }
    val answered = task.questions.filter { it.answered }
    if (answered.isNotEmpty()) {
        section("answered", "Отвеченные вопросы · ${answered.size}") { answered.separated { QuestionBlock(it) } }
    }
}

@Composable
private fun Header(task: TaskDetail) {
    val meta = statusMeta(task.status)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(task.title?.takeIf { it.isNotBlank() } ?: task.id, style = MaterialTheme.typography.headlineSmall)
        Badge(meta.label, meta.tone)
        if (task.activeProcess && task.status != "RUNNING") Badge("Процесс запущен", Tone.Blue)
        val runner = listOfNotNull(runnerLabel(task.runner), task.model).joinToString(" · ")
        Muted("$runner · итерация ${task.iteration} · обновлено ${formatDate(task.updatedAt)}")
        task.retryAt?.let { Muted("Повтор: ${formatDate(it)}") }
        task.overview?.testsSummary?.takeIf { it.total > 0 }?.let { TestsLine(it) }
    }
}

@Composable
private fun QuestionBlock(question: Question) {
    Text(question.question)
    question.reason?.takeIf { it.isNotBlank() }?.let { Muted(it) }
    if (!question.answered) {
        question.optionLines().forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        question.recommendation?.takeIf { it.isNotBlank() }?.let { Muted("Рекомендация: $it") }
    }
    question.answerData?.let {
        val label = if (question.pending) "Ответ ждёт применения" else "Ваш ответ"
        Text("$label: ${it.answer}", color = Tone.Green.color(), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MergeRequestBlock(
    mr: MergeRequest,
    onOpenMr: (String) -> Boolean,
    mrStatus: @Composable (MergeRequest) -> Unit,
) {
    val openInBrowser = rememberBrowser()
    Text(listOfNotNull(mr.repo.ifBlank { null }, mr.iid?.let { "!$it" }).joinToString(" "))
    mr.title?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    Muted("${mr.sourceBranch} → ${mr.targetBranch}")
    mrStatus(mr)
    mr.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodySmall) }
    // HTTP бывает только у локального GitLab, который доступен debug-сборке.
    mr.url?.takeIf { it.startsWith("https://") || BuildConfig.DEBUG && it.startsWith("http://") }?.let { url ->
        TextButton(onClick = { if (!onOpenMr(url)) openInBrowser(url) }) { Text("Открыть MR") }
    }
}

@Composable
private fun TimelineBlock(entry: TimelineEntry) {
    val status = entry.status?.let { statusMeta(it).label }
    Text(listOfNotNull("Итерация ${entry.number ?: entry.name}", status).joinToString(" · "))
    Muted(listOfNotNull(entry.runner?.let(::runnerLabel), formatDate(entry.updatedAt)).joinToString(" · "))
    entry.summary?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

private fun LazyListScope.bullets(key: String, title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    section(key, "$title · ${lines.size}") {
        lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun LazyListScope.section(key: String, title: String, content: @Composable ColumnScope.() -> Unit) {
    item(key = key) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            SelectionContainer {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    content()
                }
            }
        }
    }
}

@Composable
private fun <T> List<T>.separated(content: @Composable (T) -> Unit) {
    forEachIndexed { index, item ->
        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        content(item)
    }
}
