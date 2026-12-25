package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.aidashboard.data.TaskSummary
import dev.aidashboard.data.TasksResponse

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    viewModel: PollingViewModel<TasksResponse>,
    onOpen: (String) -> Unit,
    onLogout: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    Scaffold(
        bottomBar = bottomBar,
        topBar = {
            TopAppBar(
                title = { Text("Задачи") },
                actions = { TextButton(onClick = onLogout) { Text("Выйти") } },
            )
        },
    ) { padding ->
        PollingList(viewModel, padding) { response ->
            if (response.scheduler?.timerActive == false) {
                item(key = "scheduler") {
                    Text(
                        "Автозапуск очереди выключен: новые задачи сами не начнутся.",
                        color = Tone.Amber.color(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (response.tasks.isEmpty()) {
                item(key = "empty") { Text("Задач пока нет") }
            }
            val groups = response.tasks
                .sortedByDescending { it.updatedAt.orEmpty() }
                .groupBy { statusMeta(it.status).group }
            TaskGroup.entries.forEach { group ->
                val tasks = groups[group] ?: return@forEach
                item(key = "group-${group.name}") {
                    Text(
                        "${group.title} · ${tasks.size}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                items(tasks, key = { "task-${it.id}" }) { task -> TaskCard(task) { onOpen(task.id) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskCard(task: TaskSummary, onClick: () -> Unit) {
    val meta = statusMeta(task.status)
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                task.title?.takeIf { it.isNotBlank() } ?: task.id,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Badge(meta.label, meta.tone)
                if (task.activeProcess && task.status != "RUNNING") Badge("Процесс запущен", Tone.Blue)
                if (task.questionsCount > 0) Badge("Вопросов: ${task.questionsCount}", Tone.Amber)
                if (task.approvalRequestsCount > 0) Badge("Согласований: ${task.approvalRequestsCount}", Tone.Amber)
                if (task.mergeRequests.isNotEmpty()) Badge("MR: ${task.mergeRequests.size}", Tone.Gray)
            }
            task.latestSummary?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            task.testsSummary?.takeIf { it.total > 0 }?.let { TestsLine(it) }
            Text(
                "${runnerLabel(task.runner)} · итерация ${task.iteration} · ${formatDate(task.updatedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
