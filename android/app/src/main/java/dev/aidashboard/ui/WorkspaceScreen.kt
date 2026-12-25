package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.Page
import dev.aidashboard.data.Repository
import dev.aidashboard.data.Workspace
import dev.aidashboard.data.toWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime

/** [loadedAt] — время загрузки: само состояние папки во время работы задачи меняется постоянно. */
data class WorkspaceState(val data: Workspace, val loadedAt: String)

class WorkspaceViewModel(repository: Repository, taskId: String) : ViewModel() {
    private val _info = MutableStateFlow<WorkspaceState?>(null)
    val info: StateFlow<WorkspaceState?> = _info

    val files = PagedLoader(viewModelScope, FileDiff::path) {
        val git = repository.git(taskId)
        val workspace = withContext(Dispatchers.Default) { git.toWorkspace() }
        _info.value = WorkspaceState(workspace, OffsetDateTime.now().toString())
        Page(workspace.files, next = null)
    }
}

private val TABS = listOf("Изменения", "Коммиты")

/** Рабочая папка задачи на сервере Harness, только для просмотра. */
@Composable
fun WorkspaceScreen(viewModel: WorkspaceViewModel, taskId: String, onBack: () -> Unit) {
    val info by viewModel.info.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    DiffHost(viewModel.files, webUrl = null) { onOpen ->
        Scaffold(
            topBar = {
                Column {
                    BackTopBar("Git · $taskId", onBack)
                    Chips(TABS, tab) { tab = it }
                }
            },
        ) { padding ->
            if (tab == 0) {
                FileList(
                    loader = viewModel.files,
                    padding = padding,
                    empty = "Незакоммиченных изменений нет",
                    onRefresh = viewModel.files::refresh,
                    onOpen = onOpen,
                    header = { info?.let { item(key = "about") { About(it) } } },
                )
            } else {
                val state by viewModel.files.state.collectAsStateWithLifecycle()
                LaunchedEffect(viewModel) { viewModel.files.start() }
                RefreshableList(
                    loading = state.loading && !state.loaded,
                    refreshing = state.refreshing,
                    error = state.error,
                    onRefresh = viewModel.files::refresh,
                    padding = padding,
                ) {
                    val commits = info?.data?.commits ?: return@RefreshableList
                    item(key = "about") {
                        Muted(if (commits.isEmpty()) "Коммитов нет, или сервер не смог их прочитать" else "Последние коммиты, не больше пяти")
                    }
                    items(commits, key = { it.sha }) { commit ->
                        ListCard(onClick = null) {
                            Text(commit.title, style = MaterialTheme.typography.titleSmall)
                            SelectionContainer { Muted(commit.sha) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun About(state: WorkspaceState) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Muted("Рабочая папка на сервере, загружено ${formatDate(state.loadedAt)}. Имя ветки и неотправленные коммиты сервер не сообщает.")
        if (state.data.truncated) {
            Text(
                "Изменений слишком много: сервер обрезал diff, часть файлов без содержимого.",
                color = Tone.Amber.color(),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        state.data.warning?.let { Text("Git сообщил: $it", color = Tone.Amber.color(), style = MaterialTheme.typography.bodyMedium) }
    }
}
