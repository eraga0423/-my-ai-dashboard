package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GlBranch
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlTag
import dev.aidashboard.data.RefTab

private val REF_TABS = listOf(
    RefTab.Overview to "Обзор",
    RefTab.Commits to "Коммиты",
    RefTab.Changes to "Изменения",
    RefTab.Pipelines to "Пайплайны",
)

enum class CommitRange { All, Ahead, Behind }

/** Ветка или тег: история, пайплайны и сравнение с выбранной основой. */
@Composable
fun RefScreen(
    viewModel: RefViewModel,
    title: String,
    initialTab: RefTab,
    onBack: () -> Unit,
    onOpenCommit: (GlCommit) -> Unit,
    onOpenMr: (GlMergeRequest) -> Unit,
    onOpenPipeline: (GlPipeline) -> Unit,
    onCreateMr: (source: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var range by rememberSaveable { mutableStateOf(CommitRange.All) }
    var choosingBase by rememberSaveable { mutableStateOf(false) }
    val openInBrowser = rememberBrowser()
    val details = state.data
    val projectUrl = details?.project?.webUrl?.takeIf { it.startsWith("https://") }

    val screen: @Composable (onOpenFile: (FileDiff) -> Unit) -> Unit = { onOpenFile ->
        Scaffold(
            topBar = {
                Column {
                    BackTopBar(details?.name ?: title, onBack) {
                        if (projectUrl != null) {
                            TextButton(onClick = { openInBrowser("$projectUrl/-/commits/${details.head.id}") }) {
                                Text("В браузере")
                            }
                        }
                    }
                    Chips(REF_TABS.map { it.second }, REF_TABS.indexOfFirst { it.first == tab }) {
                        tab = REF_TABS[it].first
                    }
                }
            },
        ) { padding ->
            when {
                tab == RefTab.Pipelines ->
                    PipelineList(
                        loader = viewModel.pipelines,
                        padding = padding,
                        empty = "Для этой ветки или тега пайплайнов нет",
                        onOpen = onOpenPipeline,
                        header = {
                            details?.let { item(key = "run") { RunPipelineButton(it, viewModel) } }
                        },
                    )
                details == null || tab == RefTab.Overview -> RefreshableList(
                    loading = details == null && state.error == null,
                    refreshing = state.refreshing,
                    error = state.error,
                    onRefresh = viewModel::refresh,
                    padding = padding,
                ) {
                    if (details == null) return@RefreshableList
                    item(key = "head") { HeadCommit(details.head, onOpenCommit, onOpenPipeline) }
                    item(key = "compare") {
                        ComparisonBlock(
                            details = details,
                            onChooseBase = { choosingBase = true },
                            onOpenRange = {
                                range = it
                                tab = RefTab.Commits
                            },
                        )
                    }
                    val mrs = details.mergeRequests
                    if (details.branch && details.name != details.project.defaultBranch && mrs?.isEmpty() == true) {
                        item(key = "new-mr") {
                            Button(onClick = { onCreateMr(details.name) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Создать MR")
                            }
                        }
                    }
                    if (mrs == null) {
                        item(key = "mrs-hidden") { Muted("GitLab не показал MR этого проекта") }
                    } else if (mrs.isNotEmpty()) {
                        item(key = "mrs-title") { SectionTitle("Открытые MR из этой ветки") }
                        mrItems(mrs, onOpenMr)
                    }
                }
                tab == RefTab.Commits -> CommitRanges(details, range, { range = it }, viewModel::refresh, padding, onOpenCommit)
                details.diffs == null -> NoComparison(details, viewModel::refresh, padding) { choosingBase = true }
                else -> FileList(
                    loader = details.diffs,
                    padding = padding,
                    empty = "Относительно «${details.comparison?.base}» изменённых файлов нет",
                    onRefresh = viewModel::refresh,
                    onOpen = onOpenFile,
                    header = {
                        item(key = "diff-base") {
                            Muted(
                                "Что изменилось в «${details.name}» после общего предка с " +
                                    "«${details.comparison?.base}» · ${details.comparison?.mergeBase?.short() ?: "нет"}",
                            )
                        }
                    },
                )
            }
        }
    }
    val diffs = details?.diffs
    if (diffs != null) {
        val compareUrl = projectUrl?.let { "$it/-/compare/${details.comparison?.baseCommit?.id}...${details.head.id}" }
        DiffHost(diffs, compareUrl, screen)
    } else {
        screen {}
    }
    if (choosingBase) {
        BranchDialog(
            title = "С какой веткой сравнивать",
            branches = viewModel.branches,
            onChoose = {
                choosingBase = false
                viewModel.chooseBase(it)
            },
            onDismiss = { choosingBase = false },
        )
    }
}

@Composable
private fun RunPipelineButton(details: RefDetails, viewModel: RefViewModel) {
    val action by viewModel.action.state.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { confirming = true }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (action.busy) "Запускаем…" else "Запустить пайплайн…")
        }
        action.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
    }
    if (confirming) {
        ConfirmDialog(
            title = "Запустить пайплайн?",
            text = "Ветка или тег «${details.name}», проект ${details.project.path}.\n\n" +
                "GitLab возьмёт последний коммит. Если в настройках CI есть автоматический deploy, он тоже выполнится.",
            confirm = "Запустить",
            onDismiss = { confirming = false },
            onConfirm = viewModel::runPipeline,
        )
    }
}

@Composable
private fun HeadCommit(head: GlCommit, onOpenCommit: (GlCommit) -> Unit, onOpenPipeline: (GlPipeline) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("Последний коммит")
        CommitCard(head) { onOpenCommit(head) }
        head.lastPipeline?.let { pipeline -> PipelineCard(pipeline) { onOpenPipeline(pipeline) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComparisonBlock(details: RefDetails, onChooseBase: () -> Unit, onOpenRange: (CommitRange) -> Unit) {
    val comparison = details.comparison
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SectionTitle(if (comparison == null) "Сравнение" else "Сравнение с «${comparison.base}»")
            }
            TextButton(onClick = onChooseBase) { Text("Изменить") }
        }
        if (comparison == null) {
            Badge("Нет данных", Tone.Gray)
            details.compareError?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
            return@Column
        }
        val (label, tone) = divergence(comparison)
        Badge(label, tone)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (comparison.ahead.value > 0) {
                TextButton(onClick = { onOpenRange(CommitRange.Ahead) }) { Text("Впереди: ${comparison.ahead}") }
            }
            if (comparison.behind.value > 0) {
                TextButton(onClick = { onOpenRange(CommitRange.Behind) }) { Text("Отстаёт: ${comparison.behind}") }
            }
        }
        Muted("«${details.name}» ${details.head.short()} · «${comparison.base}» ${comparison.baseCommit.short()}")
        Muted("Общий предок: " + (comparison.mergeBase?.let { "${it.short()} от ${formatDate(it.committedDate)}" } ?: "нет"))
        Muted("Данные получены ${formatDate(details.fetchedAt)}")
    }
}

@Composable
private fun CommitRanges(
    details: RefDetails,
    range: CommitRange,
    onRange: (CommitRange) -> Unit,
    onRefresh: () -> Unit,
    padding: PaddingValues,
    onOpenCommit: (GlCommit) -> Unit,
) {
    val comparison = details.comparison
    val shown = if (comparison == null) CommitRange.All else range
    val loader = when (shown) {
        CommitRange.All -> details.history
        CommitRange.Ahead -> details.ahead
        CommitRange.Behind -> details.behind
    } ?: details.history
    PagedList(
        loader = loader,
        padding = padding,
        empty = if (shown == CommitRange.All) "Коммитов нет" else "Таких коммитов нет",
        onRefresh = onRefresh,
        header = {
            if (comparison != null) {
                item(key = "range") {
                    val labels = listOf(
                        "Вся история",
                        "Нет в «${comparison.base}»: ${comparison.ahead}",
                        "Только в «${comparison.base}»: ${comparison.behind}",
                    )
                    Chips(labels, shown.ordinal, inset = 0.dp) { onRange(CommitRange.entries[it]) }
                }
            }
        },
    ) { commitItems(it, onOpenCommit) }
}

@Composable
private fun NoComparison(details: RefDetails, onRefresh: () -> Unit, padding: PaddingValues, onChooseBase: () -> Unit) {
    RefreshableList(
        loading = false,
        refreshing = false,
        error = details.compareError ?: "Нет данных для сравнения",
        onRefresh = onRefresh,
        padding = padding,
    ) {
        item(key = "choose") { TextButton(onClick = onChooseBase) { Text("Выбрать ветку для сравнения") } }
    }
}

@Composable
fun BranchDialog(
    title: String,
    branches: QueryLoader<String, GlBranch>,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Box(Modifier.height(420.dp)) {
                BranchList(branches, PaddingValues(0.dp)) { onChoose(it.name) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
fun BranchList(loader: QueryLoader<String, GlBranch>, padding: PaddingValues, onOpen: (GlBranch) -> Unit) {
    SearchList(loader, padding, "Поиск веток", "Веток", GlBranch::name) { branch ->
        ListCard(onClick = { onOpen(branch) }) {
            Text(branch.name, style = MaterialTheme.typography.titleSmall)
            BranchBadges(branch)
            branch.commit?.let {
                Text(it.title, style = MaterialTheme.typography.bodyMedium)
                Muted("${it.authorName} · ${formatDate(it.committedDate)} · ${it.short()}")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BranchBadges(branch: GlBranch) {
    val badges = buildList {
        if (branch.default) add("Основная" to Tone.Blue)
        if (branch.protected) add("Защищена" to Tone.Gray)
        if (branch.merged && !branch.default) add("Слита" to Tone.Green)
        if (isStale(branch.commit?.committedDate)) add("Нет коммитов больше 3 месяцев" to Tone.Amber)
    }
    if (badges.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { badges.forEach { (label, tone) -> Badge(label, tone) } }
}

@Composable
fun TagList(loader: QueryLoader<String, GlTag>, padding: PaddingValues, onOpen: (GlTag) -> Unit) {
    SearchList(loader, padding, "Поиск тегов", "Тегов", GlTag::name) { tag ->
        ListCard(onClick = { onOpen(tag) }) {
            Text(tag.name, style = MaterialTheme.typography.titleSmall)
            if (tag.release != null) Badge("Релиз", Tone.Green)
            tag.commit?.let {
                Text(it.title, style = MaterialTheme.typography.bodyMedium)
                Muted("${formatDate(it.committedDate)} · ${it.short()}")
            }
        }
    }
}

@Composable
private fun <T> SearchList(
    loader: QueryLoader<String, T>,
    padding: PaddingValues,
    label: String,
    counter: String,
    key: (T) -> String,
    card: @Composable (T) -> Unit,
) {
    // Текст хранится в самом поле: через Flow он приходил бы с задержкой и сбивал ввод.
    var query by rememberSaveable { mutableStateOf(loader.query.value) }
    LaunchedEffect(loader) { loader.set(query) }
    val state by loader.pages.state.collectAsStateWithLifecycle()
    PagedList(
        loader = loader.pages,
        padding = padding,
        empty = if (query.isBlank()) "Пока пусто" else "Ничего не найдено",
        header = {
            item(key = "search") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SearchField(query, label) {
                        query = it
                        loader.set(it, SEARCH_DELAY_MS)
                    }
                    state.total?.let { Muted("$counter: $it") }
                }
            }
        },
    ) { items -> items(items, key = { "item-${key(it)}" }) { card(it) } }
}

private const val SEARCH_DELAY_MS = 400L

@Composable
fun SearchField(query: String, label: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = "Очистить поиск")
                }
            }
        },
        modifier = modifier.fillMaxWidth(),
    )
}
