package dev.aidashboard.ui

import androidx.compose.foundation.background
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
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.DiffLine
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlProject
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.MrFilter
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
fun Chips(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            FilterChip(selected = index == selected, onClick = { onSelect(index) }, label = { Text(label) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitLabConnectScreen(viewModel: ConnectViewModel, bottomBar: @Composable () -> Unit) {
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
    onDisconnect: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("@$username", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = { TextButton(onClick = onDisconnect) { Text("Отключить") } },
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

@Composable
fun ProjectScreen(
    viewModel: ProjectViewModel,
    title: String,
    onBack: () -> Unit,
    onOpenMr: (GlMergeRequest) -> Unit,
    onOpenCommit: (GlCommit) -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        topBar = {
            Column {
                BackTopBar(title, onBack)
                Chips(listOf("Открытые MR", "Коммиты"), tab) { tab = it }
            }
        },
    ) { padding ->
        if (tab == 0) {
            MrList(viewModel.mergeRequests, padding, onOpenMr)
        } else {
            PagedList(viewModel.commits, padding, empty = "Коммитов нет") { commitItems(it, onOpenCommit) }
        }
    }
}

@Composable
fun CommitScreen(viewModel: CommitViewModel, title: String, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val expanded = remember { SnapshotStateMap<String, Boolean>() }
    Scaffold(topBar = { BackTopBar(title, onBack) }) { padding ->
        PagedList(
            loader = viewModel.diffs,
            padding = padding,
            empty = "В коммите нет изменённых файлов",
            onRefresh = viewModel::refresh,
            header = {
                state.error?.let { item(key = "commit-error") { Text(it, color = Tone.Red.color()) } }
                state.data?.let { commit ->
                    item(key = "commit") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(commit.title, style = MaterialTheme.typography.titleLarge)
                            Muted("${commit.authorName} · ${formatDate(commit.authoredDate)} · ${commit.shortId}")
                            val body = commit.message.trim().removePrefix(commit.title).trim()
                            if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
        ) { diffItems(it, expanded) }
    }
}

@Composable
private fun MrList(loader: PagedLoader<GlMergeRequest>, padding: PaddingValues, onOpen: (GlMergeRequest) -> Unit) {
    PagedList(loader, padding, empty = "Открытых MR нет") { mrs ->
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
}

fun LazyListScope.commitItems(commits: List<GlCommit>, onOpen: (GlCommit) -> Unit) {
    items(commits, key = { it.id }) { commit ->
        ListCard(onClick = { onOpen(commit) }) {
            Text(commit.title, style = MaterialTheme.typography.titleSmall)
            Muted("${commit.authorName} · ${formatDate(commit.authoredDate)} · ${commit.shortId}")
        }
    }
}

/** Строки файла — отдельные элементы списка, чтобы большие изменения не тормозили прокрутку. */
fun LazyListScope.diffItems(files: List<FileDiff>, expanded: SnapshotStateMap<String, Boolean>) {
    files.forEach { file ->
        val open = expanded[file.path] == true
        item(key = "file-${file.path}") {
            ListCard(onClick = { expanded[file.path] = !open }) {
                Text(file.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    file.status?.let { Muted(it) }
                    Text("+${file.added}", color = Tone.Green.color(), style = MaterialTheme.typography.bodySmall)
                    Text("−${file.removed}", color = Tone.Red.color(), style = MaterialTheme.typography.bodySmall)
                    Muted(if (open) "Свернуть" else "Показать")
                }
            }
        }
        if (open) {
            // Отступ между элементами списка разорвал бы код, поэтому строки идут блоками.
            items(file.lines.chunked(LINES_PER_ITEM)) { chunk -> Column { chunk.forEach { DiffRow(it) } } }
        }
    }
}

private const val LINES_PER_ITEM = 40

@Composable
private fun DiffRow(line: DiffLine) {
    val tone = when (line.kind) {
        LineKind.Added -> Tone.Green
        LineKind.Removed -> Tone.Red
        LineKind.Hunk -> Tone.Blue
        LineKind.Context, LineKind.Note -> null
    }
    val sign = when (line.kind) {
        LineKind.Added -> "+"
        LineKind.Removed -> "−"
        else -> " "
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(tone?.color()?.copy(alpha = 0.12f) ?: Color.Transparent),
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        if (line.kind != LineKind.Hunk && line.kind != LineKind.Note) {
            CodeText("${line.number ?: ""}".padStart(4) + sign, tone?.color() ?: muted)
        }
        val textColor = if (line.kind == LineKind.Hunk || line.kind == LineKind.Note) muted else MaterialTheme.colorScheme.onSurface
        CodeText(line.text, textColor, Modifier.weight(1f))
    }
}

@Composable
private fun CodeText(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, color = color, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, modifier = modifier)
}

@Composable
fun ListCard(onClick: () -> Unit, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardDefaults.shape)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}
