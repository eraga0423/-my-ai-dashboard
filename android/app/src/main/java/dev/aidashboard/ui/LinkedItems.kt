package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.TasksResponse
import dev.aidashboard.data.tasksOf

/** Текущее состояние MR в GitLab: Harness помнит только то, что было при публикации. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveMrStatus(viewModel: PollingViewModel<GlMergeRequest>) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PollWhileVisible(viewModel)
    state.data?.let { mr ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOfNotNull(
                mrState(mr.state),
                mr.mergeStatus?.takeIf { mr.state == "opened" }?.let(::mergeStatus),
                mr.pipeline?.let { pipelineStatus(it.status) },
            ).forEach { (label, tone) -> Badge(label, tone) }
        }
    }
    state.error?.let { Muted("Состояние в GitLab не обновлено. $it") }
}

/** Задачи Harness, которые создали этот MR. Без связи ничего не показывается. */
@Composable
fun LinkedTasks(viewModel: PollingViewModel<TasksResponse>, mrUrl: String?, onOpen: (String) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PollWhileVisible(viewModel)
    val tasks = tasksOf(mrUrl, state.data?.tasks.orEmpty())
    if (tasks.isEmpty()) {
        if (state.data == null) state.error?.let { Muted("Связанные задачи Harness не загружены. $it") }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tasks.forEach { task ->
            ListCard(onClick = { onOpen(task.id) }) {
                Muted("Задача Harness")
                Text(task.title?.takeIf { it.isNotBlank() } ?: task.id)
                val meta = statusMeta(task.status)
                Badge(meta.label, meta.tone)
            }
        }
    }
}
