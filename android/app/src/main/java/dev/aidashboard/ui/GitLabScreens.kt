package dev.aidashboard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.GlBranch
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.GlProject
import dev.aidashboard.data.GlTag
import dev.aidashboard.data.MrFilter
import dev.aidashboard.data.ProjectTab
import dev.aidashboard.data.parseServerUrl

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
            }
        },
        actions = { actions() },
    )
}

@Composable
fun Chips(labels: List<String>, selected: Int, inset: Dp = 16.dp, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = inset),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            FilterChip(selected = index == selected, onClick = { onSelect(index) }, label = { Text(label) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitLabConnectScreen(viewModel: ConnectViewModel, linkPending: Boolean, bottomBar: @Composable () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var server by rememberSaveable { mutableStateOf(viewModel.initialServer) }
    // Токен намеренно не попадает в сохраняемое состояние.
    var token by remember { mutableStateOf("") }
    val openInBrowser = rememberBrowser()
    val serverUrl = parseServerUrl(server, allowLocalHttp = BuildConfig.DEBUG)

    Scaffold(topBar = { TopAppBar(title = { Text("GitLab") }) }, bottomBar = bottomBar) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (linkPending) Text("Ссылка откроется сразу после подключения.", color = Tone.Blue.color())
            Text("Подключите GitLab личным токеном (personal access token).")
            Muted(
                "Для одобрения MR нужен scope api, только для просмотра хватит read_api. " +
                    "Задайте короткий срок действия. Токен хранится на телефоне в зашифрованном виде.",
            )
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("Адрес GitLab") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("Токен") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            state.error?.let { Text(it, color = Tone.Red.color()) }
            Button(
                onClick = { viewModel.connect(server, token) },
                enabled = !state.busy && token.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.busy) "Подключаем…" else "Подключить") }
            TextButton(
                onClick = {
                    openInBrowser("$serverUrl-/user_settings/personal_access_tokens?name=AI+Dashboard&scopes=api")
                },
                enabled = serverUrl != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Создать токен в GitLab") }
        }
    }
}

private val HOME_TABS = listOf("На ревью", "Назначены мне", "Мои", "Проекты")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitLabHomeScreen(
    viewModel: GitLabHomeViewModel,
    username: String,
    onOpenMr: (GlMergeRequest) -> Unit,
    onOpenProject: (GlProject) -> Unit,
    onOpenLink: (String) -> Unit,
    onDisconnect: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    if (pasting) {
        PasteLinkDialog(
            onOpen = {
                pasting = false
                onOpenLink(it)
            },
            onDismiss = { pasting = false },
        )
    }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("@$username", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        TextButton(onClick = { pasting = true }) { Text("Ссылка") }
                        TextButton(onClick = onDisconnect) { Text("Отключить") }
                    },
                )
                Chips(HOME_TABS, tab) { tab = it }
            }
        },
        bottomBar = bottomBar,
    ) { padding ->
        val filter = MrFilter.entries.getOrNull(tab)
        if (filter != null) {
            MrList(viewModel.mergeRequests.getValue(filter), padding, onOpenMr)
        } else {
            PagedList(viewModel.projects, padding, empty = "Нет проектов, в которых вы участвуете") { projects ->
                items(projects, key = { it.id }) { project ->
                    ListCard(onClick = { onOpenProject(project) }) {
                        Text(project.name.ifBlank { project.path }, style = MaterialTheme.typography.titleMedium)
                        Muted("${project.path} · ${formatDate(project.lastActivityAt)}")
                    }
                }
            }
        }
    }
}

private val PROJECT_TABS = listOf(
    ProjectTab.MergeRequests to "Открытые MR",
    ProjectTab.Branches to "Ветки",
    ProjectTab.Commits to "Коммиты",
    ProjectTab.Pipelines to "Пайплайны",
    ProjectTab.Tags to "Теги",
)

@Composable
fun ProjectScreen(
    viewModel: ProjectViewModel,
    title: String,
    initialTab: ProjectTab,
    onBack: () -> Unit,
    onOpenMr: (GlMergeRequest) -> Unit,
    onOpenBranch: (GlBranch) -> Unit,
    onOpenTag: (GlTag) -> Unit,
    onOpenCommit: (GlCommit) -> Unit,
    onOpenPipeline: (GlPipeline) -> Unit,
    onCreateMr: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    Scaffold(
        topBar = {
            Column {
                BackTopBar(title, onBack)
                Chips(PROJECT_TABS.map { it.second }, PROJECT_TABS.indexOfFirst { it.first == tab }) {
                    tab = PROJECT_TABS[it].first
                }
            }
        },
    ) { padding ->
        when (tab) {
            ProjectTab.MergeRequests -> MrList(viewModel.mergeRequests, padding, onOpenMr) {
                item(key = "new-mr") {
                    OutlinedButton(onClick = onCreateMr, modifier = Modifier.fillMaxWidth()) { Text("Создать MR") }
                }
            }
            ProjectTab.Branches -> BranchList(viewModel.branches, padding, onOpenBranch)
            ProjectTab.Commits -> PagedList(
                loader = viewModel.commits,
                padding = padding,
                empty = "Коммитов нет",
                header = { item(key = "ref") { Muted("История основной ветки") } },
            ) { commitItems(it, onOpenCommit) }
            ProjectTab.Pipelines -> ProjectPipelines(viewModel.pipelines, padding, onOpenPipeline)
            ProjectTab.Tags -> TagList(viewModel.tags, padding, onOpenTag)
        }
    }
}

@Composable
fun CommitScreen(
    viewModel: CommitViewModel,
    title: String,
    onBack: () -> Unit,
    onOpenPipeline: (GlPipeline) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val webUrl = state.data?.webUrl?.takeIf { it.startsWith("https://") }
    DiffHost(viewModel.diffs, webUrl) { onOpen ->
        Scaffold(topBar = { BackTopBar(title, onBack) }) { padding ->
            FileList(
                loader = viewModel.diffs,
                padding = padding,
                empty = "В коммите нет изменённых файлов",
                onRefresh = viewModel::refresh,
                onOpen = onOpen,
                header = {
                    state.error?.let { item(key = "commit-error") { Text(it, color = Tone.Red.color()) } }
                    state.data?.let { commit -> item(key = "commit") { CommitHeader(commit, onOpenPipeline) } }
                },
            )
        }
    }
}

@Composable
private fun CommitHeader(commit: GlCommit, onOpenPipeline: (GlPipeline) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(commit.title, style = MaterialTheme.typography.titleLarge)
        Muted("${commit.authorName} · ${formatDate(commit.authoredDate)}")
        SelectionContainer { Muted(commit.id) }
        val body = commit.message.trim().removePrefix(commit.title).trim()
        if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyMedium)
        commit.lastPipeline?.let { pipeline -> PipelineCard(pipeline) { onOpenPipeline(pipeline) } }
    }
}

@Composable
private fun MrList(
    loader: PagedLoader<GlMergeRequest>,
    padding: PaddingValues,
    onOpen: (GlMergeRequest) -> Unit,
    header: LazyListScope.() -> Unit = {},
) {
    PagedList(loader, padding, empty = "Открытых MR нет", header = header) { mrItems(it, onOpen) }
}

fun LazyListScope.mrItems(mrs: List<GlMergeRequest>, onOpen: (GlMergeRequest) -> Unit) {
    items(mrs, key = { it.id }) { mr ->
        ListCard(onClick = { onOpen(mr) }) {
            Text(
                mr.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            mr.mergeStatus?.let { mergeStatus(it) }?.let { (label, tone) -> Badge(label, tone) }
            Muted(mr.references?.full?.ifBlank { null } ?: "!${mr.iid}")
            Muted("${mr.author?.name ?: "—"} · ${formatDate(mr.updatedAt)}")
        }
    }
}

fun LazyListScope.commitItems(commits: List<GlCommit>, onOpen: (GlCommit) -> Unit) {
    items(commits, key = { it.id }) { commit ->
        CommitCard(commit) { onOpen(commit) }
    }
}

@Composable
fun CommitCard(commit: GlCommit, onClick: () -> Unit) {
    ListCard(onClick) {
        Text(commit.title, style = MaterialTheme.typography.titleSmall)
        Muted("${commit.authorName} · ${formatDate(commit.authoredDate)} · ${commit.short()}")
    }
}

@Composable
fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium)

/** Без [onClick] карточка только показывает данные. */
@Composable
fun ListCard(onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardDefaults.shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}
