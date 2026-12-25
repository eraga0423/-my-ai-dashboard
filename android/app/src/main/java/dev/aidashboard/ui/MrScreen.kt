package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlDiscussion
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlPosition
import dev.aidashboard.data.HarnessJson
import dev.aidashboard.data.MrTab
import dev.aidashboard.data.commentPosition
import dev.aidashboard.data.lineThreads
import kotlinx.serialization.Serializable

private val MR_TABS = listOf(
    MrTab.Overview to "Обзор",
    MrTab.Changes to "Изменения",
    MrTab.Discussions to "Обсуждения",
    MrTab.Commits to "Коммиты",
    MrTab.Pipelines to "Пайплайны",
)

@Composable
fun MrScreen(
    viewModel: MrViewModel,
    iid: Long,
    initialTab: MrTab,
    onBack: () -> Unit,
    onOpenCommit: (GlCommit) -> Unit,
    onOpenPipeline: (GlPipeline) -> Unit,
    /** Задачи Harness, связанные с MR по этому адресу. */
    linkedTasks: @Composable (url: String?) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    val openInBrowser = rememberBrowser()
    val webUrl = state.data?.mr?.webUrl?.takeIf { it.startsWith("https://") }
    val refs = state.data?.mr?.diffRefs
    val threads by viewModel.discussions.state.collectAsStateWithLifecycle()
    val talk by viewModel.talk.state.collectAsStateWithLifecycle()
    var openFile by rememberSaveable { mutableStateOf<String?>(null) }
    // Форма хранит само место, а не номер строки на экране: после обновления строка может быть другой.
    var form by rememberSaveable { mutableStateOf<String?>(null) }
    var formStarted by rememberSaveable { mutableStateOf(0) }
    var resolving by remember { mutableStateOf<GlDiscussion?>(null) }
    fun compose(target: CommentTarget) {
        viewModel.talk.clearError()
        formStarted = talk.done
        form = HarnessJson.encodeToString(CommentTarget.serializer(), target)
    }
    fun actions(onOpenFile: ((String) -> Unit)?) = ThreadActions(
        onReply = { compose(CommentTarget(discussion = it.id, quote = it.notes.firstOrNull()?.body?.take(200))) },
        onResolve = { resolving = it },
        onOpenFile = onOpenFile,
    )
    LaunchedEffect(talk.done) {
        when {
            talk.done > formStarted -> form = null
            // Приложение перезапустилось: счёт начался заново, а набранный текст нужно сохранить.
            talk.done < formStarted -> formStarted = talk.done
        }
    }
    // Обсуждения нужны и в изменениях: они показываются под своими строками.
    LaunchedEffect(tab, threads.items.size, threads.next) {
        if (tab == MrTab.Changes || tab == MrTab.Discussions) {
            viewModel.discussions.start()
            if (threads.next != null && threads.items.size < MAX_THREADS) viewModel.discussions.more()
        }
    }
    val lines = remember(threads.items, refs) { lineThreads(threads.items, refs) }
    val comments = refs?.let {
        DiffComments(
            threads = lines,
            onComment = { file, line -> commentPosition(it, file, line)?.let { place -> compose(CommentTarget(position = place)) } },
            card = { thread -> ThreadCard(thread, it, actions(null)) },
        )
    }

    DiffHost(
        loader = viewModel.diffs,
        webUrl = webUrl?.let { "$it/diffs" },
        openPath = openFile,
        onOpenPath = { openFile = it },
        comments = comments,
    ) { onOpenFile ->
        Scaffold(
            topBar = {
                Column {
                    BackTopBar("MR !$iid", onBack) {
                        webUrl?.let { url -> TextButton(onClick = { openInBrowser(url) }) { Text("В браузере") } }
                    }
                    Chips(MR_TABS.map { it.second }, MR_TABS.indexOfFirst { it.first == tab }) { tab = MR_TABS[it].first }
                }
            },
        ) { padding ->
            when (tab) {
                MrTab.Overview -> Overview(viewModel, state, padding, linkedTasks)
                MrTab.Changes ->
                    FileList(viewModel.diffs, padding, "Изменённых файлов нет", viewModel::refresh, onOpenFile)
                MrTab.Discussions -> DiscussionList(
                    loader = viewModel.discussions,
                    refs = refs,
                    padding = padding,
                    onRefresh = viewModel::refresh,
                    onComment = { compose(CommentTarget()) },
                    actions = actions { path ->
                        tab = MrTab.Changes
                        openFile = path
                    },
                )
                MrTab.Commits -> PagedList(viewModel.commits, padding, "Коммитов нет", viewModel::refresh) {
                    commitItems(it, onOpenCommit)
                }
                MrTab.Pipelines -> PipelineList(
                    loader = viewModel.pipelines,
                    padding = padding,
                    empty = "Пайплайнов для этого MR нет",
                    onOpen = onOpenPipeline,
                    onRefresh = viewModel::refresh,
                )
            }
        }
    }

    form?.let { saved ->
        val target = remember(saved) { HarnessJson.decodeFromString(CommentTarget.serializer(), saved) }
        CommentDialog(
            title = if (target.discussion != null) "Ответ в !$iid" else "Комментарий к !$iid",
            place = target.position?.let(::placeTitle) ?: target.quote?.let { "На: $it" } ?: "Ко всему MR",
            state = talk,
            onSend = { text ->
                if (target.discussion != null) viewModel.reply(target.discussion, text) else viewModel.comment(text, target.position)
            },
            onDismiss = { form = null },
        )
    }
    resolving?.let { thread ->
        val solved = thread.resolved
        ConfirmDialog(
            title = if (solved) "Открыть обсуждение снова?" else "Отметить обсуждение решённым?",
            text = thread.notes.firstOrNull()?.body.orEmpty().take(200),
            confirm = if (solved) "Открыть снова" else "Решить",
            onDismiss = { resolving = null },
            onConfirm = { viewModel.resolve(thread.id, !solved) },
        )
    }
    // Ошибка отправки видна в самой форме, остальные — отдельно: карточка могла быть и в списке, и под строкой.
    if (form == null) {
        talk.error?.let { message ->
            AlertDialog(
                onDismissRequest = viewModel.talk::clearError,
                title = { Text("Не получилось") },
                text = { Text(message) },
                confirmButton = { TextButton(onClick = viewModel.talk::clearError) { Text("Понятно") } },
            )
        }
    }
}

/** Куда отправить текст: в обсуждение, к строке или, если ничего не задано, ко всему MR. */
@Serializable
private data class CommentTarget(
    val position: GlPosition? = null,
    val discussion: String? = null,
    val quote: String? = null,
)

private const val MAX_THREADS = 500

@Composable
private fun Overview(
    viewModel: MrViewModel,
    state: LoadState<MrDetails>,
    padding: PaddingValues,
    linkedTasks: @Composable (url: String?) -> Unit,
) {
    RefreshableList(
        loading = state.data == null && state.error == null,
        refreshing = state.refreshing,
        error = state.error,
        onRefresh = viewModel::refresh,
        padding = padding,
    ) {
        state.data?.let { details ->
            item(key = "summary") { Summary(details) }
            item(key = "actions") { MrActions(viewModel, details) }
            item(key = "tasks") { linkedTasks(details.mr.webUrl) }
            details.mr.description?.takeIf { it.isNotBlank() }?.let { text ->
                item(key = "description") {
                    SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                }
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
