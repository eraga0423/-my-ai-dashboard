package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Вопрос, на который нужно ответить до запроса в GitLab. */
private class Question(val title: String, val text: String, val confirm: String, val onConfirm: () -> Unit)

/** Одобрение, слияние и состояние MR. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MrActions(viewModel: MrViewModel, details: MrDetails) {
    val action by viewModel.action.state.collectAsStateWithLifecycle()
    val plan by viewModel.plan.collectAsStateWithLifecycle()
    var question by remember { mutableStateOf<Question?>(null) }
    val mr = details.mr
    val idle = !action.busy

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ApprovalBlock(details, idle, viewModel) { question = it }
        if (mr.state == "opened") {
            if (mr.autoMerge) {
                Text("GitLab сольёт этот MR сам, когда пройдут проверки")
                OutlinedButton(
                    onClick = {
                        question = Question("Отменить автослияние !${mr.iid}?", mr.title, "Отменить автослияние", viewModel::cancelAutoMerge)
                    },
                    enabled = idle,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Отменить автослияние") }
            } else {
                val block = mergeBlock(mr)
                // Пока GitLab проверяет MR, кнопка доступна: перед слиянием состояние запрашивается заново.
                if (block == null || (mr.user?.canMerge == true && mr.mergeStatus?.let { mergeStatus(it).second } == Tone.Gray && !mr.draft)) {
                    Button(onClick = { viewModel.prepareMerge(mr) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text("Слить…")
                    }
                } else {
                    Muted(block)
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mr.state == "opened" && mr.draft) {
                TextButton(
                    onClick = {
                        question = Question("Снять пометку «Черновик»?", withoutDraft(mr.title), "Готов к ревью", viewModel::markReady)
                    },
                    enabled = idle,
                ) { Text("Готов к ревью") }
            }
            if (mr.state == "opened") {
                TextButton(
                    onClick = {
                        question = Question("Закрыть !${mr.iid} без слияния?", "${mr.title}\n\nMR можно будет открыть снова.", "Закрыть MR", viewModel::close)
                    },
                    enabled = idle,
                ) { Text("Закрыть MR", color = Tone.Red.color()) }
            }
            if (mr.state == "closed") {
                TextButton(
                    onClick = { question = Question("Открыть !${mr.iid} снова?", mr.title, "Открыть снова", viewModel::reopen) },
                    enabled = idle,
                ) { Text("Открыть снова") }
            }
        }
        if (action.busy) Muted("Ждём ответа GitLab…")
        action.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
    }

    question?.let { ConfirmDialog(it.title, it.text, it.confirm, onDismiss = { question = null }, onConfirm = it.onConfirm) }
    plan?.let { MergeDialog(it, viewModel::dismissMerge) { squash, remove, wait -> viewModel.merge(it, squash, remove, wait) } }
}

@Composable
private fun ApprovalBlock(details: MrDetails, idle: Boolean, viewModel: MrViewModel, ask: (Question) -> Unit) {
    val mr = details.mr
    val approvals = details.approvals
    if (approvals == null) {
        Muted("GitLab не показал сведения об одобрениях")
        return
    }
    val names = approvals.approvedBy.joinToString { it.user.name }
    Text(if (names.isEmpty()) "Пока никто не одобрил" else "Одобрили: $names")
    if (approvals.required > 0) Muted("Нужно одобрений: ${approvals.required}, осталось: ${approvals.left}")
    val sha = mr.sha
    if (mr.state != "opened") return
    when {
        approvals.userHasApproved -> OutlinedButton(
            onClick = { ask(Question("Снять одобрение с !${mr.iid}?", mr.title, "Снять", viewModel::unapprove)) },
            enabled = idle,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Снять одобрение") }
        !approvals.userCanApprove -> Muted("Вы не можете одобрить этот MR")
        approvals.passwordRequired -> Muted("Проект требует пароль при одобрении: одобрите MR в браузере")
        sha != null -> Button(
            onClick = {
                val text = "${mr.title}\n\nВерсия ${sha.take(8)}, ветка ${mr.targetBranch}"
                ask(Question("Одобрить !${mr.iid}?", text, "Одобрить") { viewModel.approve(sha) })
            },
            enabled = idle,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Одобрить") }
    }
}

@Composable
private fun MergeDialog(plan: MergePlan, onDismiss: () -> Unit, onMerge: (squash: Boolean, remove: Boolean, wait: Boolean) -> Unit) {
    val mr = plan.mr
    var squash by remember(plan) { mutableStateOf(plan.squash) }
    var remove by remember(plan) { mutableStateOf(mr.removeSourceBranch) }
    var wait by remember(plan) { mutableStateOf(plan.pipelineRunning || plan.mustWait) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Слить !${mr.iid} в «${mr.targetBranch}»?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mr.title)
                Muted("${mr.sourceBranch} → ${mr.targetBranch} · версия ${mr.sha?.take(8)}")
                val pipeline = mr.pipeline
                if (pipeline == null) {
                    Badge("Пайплайна нет", Tone.Gray)
                } else {
                    val (label, tone) = pipelineStatus(pipeline.status)
                    Badge(label, tone)
                    if (pipeline.status == "failed") {
                        Text("Пайплайн упал, но проект всё равно разрешает слияние.", color = Tone.Red.color())
                    }
                }
                if (plan.pipelineRunning || plan.mustWait) {
                    CheckRow("Дождаться пайплайна", wait, enabled = !plan.mustWait) { wait = it }
                }
                if (plan.squashChoice != null) {
                    CheckRow("Объединить коммиты в один (squash)", squash) { squash = it }
                } else {
                    Muted(if (plan.squash) "Коммиты будут объединены в один: так настроен проект" else "Squash в проекте запрещён")
                }
                CheckRow("Удалить ветку «${mr.sourceBranch}»", remove) { remove = it }
                Muted("Отменить слияние в приложении нельзя.")
            }
        },
        confirmButton = {
            TextButton(onClick = { onMerge(squash, remove, wait) }) { Text(if (wait) "Слить после пайплайна" else "Слить сейчас") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
fun CheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}
