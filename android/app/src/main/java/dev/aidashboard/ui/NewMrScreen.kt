package dev.aidashboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.aidashboard.data.CommitCount
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.NewMergeRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** Что попадёт в MR. [title] — подсказка для названия. */
data class MrPreview(val commits: CommitCount, val title: String)

class NewMrViewModel(private val repository: GitLabRepository, private val project: String) : ViewModel() {
    val branches = branchLoader(viewModelScope, repository, project)
    val action = WriteAction(viewModelScope)

    private val _defaultBranch = MutableStateFlow<String?>(null)
    val defaultBranch: StateFlow<String?> = _defaultBranch
    private val _preview = MutableStateFlow(LoadState<MrPreview>())
    val preview: StateFlow<LoadState<MrPreview>> = _preview
    private val _created = MutableStateFlow<GlMergeRequest?>(null)
    val created: StateFlow<GlMergeRequest?> = _created
    private var job: Job? = null

    init {
        viewModelScope.launch {
            try {
                _defaultBranch.value = repository.read { project(it, project) }.defaultBranch
            } catch (_: IOException) {
                // Ветку можно выбрать вручную.
            }
        }
    }

    fun compare(source: String, target: String) {
        job?.cancel()
        _preview.value = LoadState()
        if (source.isEmpty() || target.isEmpty() || source == target) return
        job = viewModelScope.launch {
            _preview.value = try {
                coroutineScope {
                    val count = async { repository.read { countCommits(it, project, target, source) } }
                    val head = repository.read { commit(it, project, source) }
                    // Один коммит обычно и описывает весь MR; иначе GitLab тоже берёт имя ветки.
                    val title = if (count.await() == CommitCount(1)) head.title else titleFromBranch(source)
                    LoadState(MrPreview(count.await(), title))
                }
            } catch (e: IOException) {
                LoadState(error = errorText(e))
            }
        }
    }

    fun create(request: NewMergeRequest) = action.run {
        _created.value = repository.write { createMergeRequest(it, project, request) }
    }
}

fun titleFromBranch(branch: String): String =
    branch.substringAfterLast('/').replace('-', ' ').replace('_', ' ').trim().replaceFirstChar(Char::uppercase)

private enum class Side { Source, Target }

@Composable
fun NewMrScreen(viewModel: NewMrViewModel, initialSource: String, onBack: () -> Unit, onCreated: (GlMergeRequest) -> Unit) {
    val action by viewModel.action.state.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val created by viewModel.created.collectAsStateWithLifecycle()
    val defaultBranch by viewModel.defaultBranch.collectAsStateWithLifecycle()
    var source by rememberSaveable { mutableStateOf(initialSource) }
    var target by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var titleEdited by rememberSaveable { mutableStateOf(false) }
    var description by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf(false) }
    var removeBranch by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf<Side?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(defaultBranch) { if (target.isEmpty()) defaultBranch?.let { target = it } }
    LaunchedEffect(source, target) { viewModel.compare(source, target) }
    LaunchedEffect(preview) { preview.data?.let { if (!titleEdited) title = it.title } }
    LaunchedEffect(created) { created?.let(onCreated) }

    // Набранный текст не должен пропасть от случайного «Назад».
    val leave = { if (description.isNotBlank() || titleEdited) leaving = true else onBack() }
    BackHandler { leave() }

    val commits = preview.data?.commits
    val problem = when {
        source.isEmpty() -> "Выберите ветку с изменениями"
        target.isEmpty() -> "Выберите ветку, в которую сливать"
        source == target -> "Ветки должны быть разными"
        commits?.value == 0 -> "В «$source» нет коммитов, которых нет в «$target»"
        else -> null
    }

    Scaffold(topBar = { BackTopBar("Новый MR", leave) }, modifier = Modifier.imePadding()) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BranchField("Из ветки", source) { choosing = Side.Source }
            BranchField("В ветку", target) { choosing = Side.Target }
            when {
                problem != null -> Muted(problem)
                commits != null -> Muted("Новых коммитов: $commits")
                preview.error != null -> Text("Не удалось сравнить ветки: ${preview.error}", color = Tone.Red.color())
                else -> Muted("Сравниваем ветки…")
            }
            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it
                    titleEdited = true
                },
                label = { Text("Название") },
                enabled = !action.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Описание, можно в Markdown") },
                enabled = !action.busy,
                minLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            CheckRow("Черновик", draft) { draft = it }
            CheckRow("Удалить ветку после слияния", removeBranch) { removeBranch = it }
            action.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
            Button(
                onClick = { confirming = true },
                enabled = problem == null && title.isNotBlank() && !action.busy && created == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (action.busy) "Создаём…" else "Создать MR…") }
        }
    }

    // GitLab помечает черновики приставкой в названии.
    val fullTitle = withoutDraft(title.trim()).let { if (draft) "Draft: $it" else title.trim() }
    if (confirming) {
        ConfirmDialog(
            title = "Создать MR?",
            text = "$fullTitle\n\n$source → $target",
            confirm = "Создать",
            onDismiss = { confirming = false },
            onConfirm = {
                viewModel.create(NewMergeRequest(source, target, fullTitle, description.trim(), removeBranch))
            },
        )
    }
    if (leaving) {
        ConfirmDialog(
            title = "Выйти без создания MR?",
            text = "Название и описание не сохранятся.",
            confirm = "Выйти",
            onDismiss = { leaving = false },
            onConfirm = onBack,
        )
    }
    choosing?.let { side ->
        BranchDialog(
            title = if (side == Side.Source) "Из какой ветки" else "В какую ветку",
            branches = viewModel.branches,
            onChoose = {
                if (side == Side.Source) source = it else target = it
                choosing = null
            },
            onDismiss = { choosing = null },
        )
    }
}

@Composable
private fun BranchField(label: String, branch: String, onClick: () -> Unit) {
    ListCard(onClick) {
        Muted(label)
        Text(branch.ifEmpty { "Выбрать…" }, style = MaterialTheme.typography.titleSmall)
    }
}
