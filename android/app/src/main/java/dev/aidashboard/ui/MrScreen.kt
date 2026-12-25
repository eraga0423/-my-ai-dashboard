package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.GlCommit

@Composable
fun MrScreen(viewModel: MrViewModel, iid: Long, onBack: () -> Unit, onOpenCommit: (GlCommit) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    val expanded = remember { SnapshotStateMap<String, Boolean>() }
    val openInBrowser = rememberBrowser()
    Scaffold(
        topBar = {
            Column {
                BackTopBar("MR !$iid", onBack) {
                    state.data?.mr?.webUrl?.takeIf { it.startsWith("https://") }?.let { url ->
                        TextButton(onClick = { openInBrowser(url) }) { Text("В браузере") }
                    }
                }
                Chips(listOf("Обзор", "Изменения", "Коммиты"), tab) { tab = it }
            }
        },
    ) { padding ->
        when (tab) {
            0 -> RefreshableList(
                loading = state.data == null && state.error == null,
                refreshing = state.refreshing,
                error = state.error,
                onRefresh = viewModel::refresh,
                padding = padding,
            ) {
                state.data?.let { details ->
                    item(key = "summary") { Summary(details) }
                    item(key = "approval") { ApprovalBlock(viewModel, details) }
                    details.mr.description?.takeIf { it.isNotBlank() }?.let { text ->
                        item(key = "description") {
                            SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
            1 -> PagedList(viewModel.diffs, padding, "Изменённых файлов нет", viewModel::refresh) {
                diffItems(it, expanded)
            }
            else -> PagedList(viewModel.commits, padding, "Коммитов нет", viewModel::refresh) {
                commitItems(it, onOpenCommit)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Summary(details: MrDetails) {
    val mr = details.mr
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(mr.title, style = MaterialTheme.typography.titleLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val badges = listOfNotNull(
                mrState(mr.state),
                mr.mergeStatus?.takeIf { mr.state == "opened" }?.let(::mergeStatus),
                mr.pipeline?.let { pipelineStatus(it.status) },
            )
            badges.forEach { (label, tone) -> Badge(label, tone) }
        }
        Muted("${mr.sourceBranch} → ${mr.targetBranch}")
        Muted("${mr.author?.name ?: "—"} · обновлён ${formatDate(mr.updatedAt)}")
        if (mr.reviewers.isNotEmpty()) Muted("Ревьюеры: " + mr.reviewers.joinToString { it.name })
    }
}

@Composable
private fun ApprovalBlock(viewModel: MrViewModel, details: MrDetails) {
    val action by viewModel.action.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    val mr = details.mr
    val approvals = details.approvals
    val approved = approvals?.userHasApproved == true

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (approvals == null) {
            Muted("GitLab не показал сведения об одобрениях")
        } else {
            val names = approvals.approvedBy.joinToString { it.user.name }
            Text(if (names.isEmpty()) "Пока никто не одобрил" else "Одобрили: $names")
            if (approvals.required > 0) Muted("Нужно одобрений: ${approvals.required}, осталось: ${approvals.left}")
        }
        val sha = mr.sha
        if (mr.state == "opened" && approvals != null) {
            when {
                approved -> OutlinedButton(
                    onClick = { confirming = true },
                    enabled = !action.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (action.busy) "Отправляем…" else "Снять одобрение") }
                !approvals.userCanApprove -> Muted("Вы не можете одобрить этот MR")
                approvals.passwordRequired -> Muted("Проект требует пароль при одобрении: одобрите MR в браузере")
                sha != null -> Button(
                    onClick = { confirming = true },
                    enabled = !action.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (action.busy) "Отправляем…" else "Одобрить") }
            }
        }
        action.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }

        if (confirming) {
            AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text(if (approved) "Снять одобрение с !${mr.iid}?" else "Одобрить !${mr.iid}?") },
                text = {
                    Text(if (approved) mr.title else "${mr.title}\n\nВерсия ${sha?.take(8)}, ветка ${mr.targetBranch}")
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirming = false
                        if (approved) viewModel.unapprove() else sha?.let(viewModel::approve)
                    }) { Text(if (approved) "Снять" else "Одобрить") }
                },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text("Отмена") } },
            )
        }
    }
}
