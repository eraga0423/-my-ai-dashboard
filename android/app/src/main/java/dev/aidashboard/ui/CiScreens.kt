package dev.aidashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.CiAction
import dev.aidashboard.data.GlJob
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.JobLog
import dev.aidashboard.data.LogColor
import dev.aidashboard.data.LogLine
import dev.aidashboard.data.PipelineJob
import dev.aidashboard.data.jobActions
import dev.aidashboard.data.pipelineActions
import dev.aidashboard.data.refTitle
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

@Composable
fun PipelineList(
    loader: PagedLoader<GlPipeline>,
    padding: PaddingValues,
    empty: String,
    onOpen: (GlPipeline) -> Unit,
    onRefresh: () -> Unit = loader::refresh,
    header: LazyListScope.() -> Unit = {},
) {
    PagedList(loader, padding, empty, onRefresh, header) { pipelines ->
        items(pipelines, key = { it.id }) { pipeline -> PipelineCard(pipeline) { onOpen(pipeline) } }
    }
}

private val PIPELINE_FILTERS = listOf(
    null to "Все",
    "running" to "Идут",
    "failed" to "Упали",
    "success" to "Пройдены",
    "manual" to "Ждут запуска",
)

@Composable
fun ProjectPipelines(loader: QueryLoader<String?, GlPipeline>, padding: PaddingValues, onOpen: (GlPipeline) -> Unit) {
    val status by loader.query.collectAsStateWithLifecycle()
    PipelineList(
        loader = loader.pages,
        padding = padding,
        empty = if (status == null) "Пайплайнов нет" else "Пайплайнов с таким статусом нет",
        onOpen = onOpen,
        header = {
            item(key = "filter") {
                Chips(PIPELINE_FILTERS.map { it.second }, PIPELINE_FILTERS.indexOfFirst { it.first == status }, inset = 0.dp) {
                    loader.set(PIPELINE_FILTERS[it].first)
                }
            }
        },
    )
}

@Composable
fun PipelineCard(pipeline: GlPipeline, onClick: () -> Unit) {
    ListCard(onClick) {
        val (label, tone) = pipelineStatus(pipeline.status)
        Badge(label, tone)
        pipeline.name?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        pipeline.ref?.let { Text(refTitle(it), style = MaterialTheme.typography.bodyMedium) }
        Muted(
            listOfNotNull(
                "#${pipeline.id}",
                pipeline.sha?.take(8),
                pipeline.source?.let(::pipelineSource),
                pipeline.createdAt?.let { formatDate(it) },
            ).joinToString(" · "),
        )
    }
}

@Composable
fun PipelineScreen(
    viewModel: PipelineViewModel,
    id: Long,
    onBack: () -> Unit,
    onOpenJob: (GlJob) -> Unit,
    onOpenPipeline: (GlPipeline) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val openInBrowser = rememberBrowser()
    Scaffold(
        topBar = {
            BackTopBar("Пайплайн #$id", onBack) {
                state.data?.pipeline?.webUrl?.takeIf { it.startsWith("https://") }?.let { url ->
                    TextButton(onClick = { openInBrowser(url) }) { Text("В браузере") }
                }
            }
        },
    ) { padding ->
        PollingList(viewModel, padding) { details ->
            item(key = "pipeline") { PipelineHeader(details.pipeline) }
            item(key = "actions") {
                val pipeline = details.pipeline
                val place = listOfNotNull(pipeline.ref?.let(::refTitle), pipeline.sha?.take(8)).joinToString(" · ")
                CiButtons(viewModel.action, pipelineActions(pipeline.status, details.stages), viewModel::act) { action ->
                    if (action == CiAction.Retry) {
                        CiQuestion(
                            "Повторить пайплайн #$id?",
                            "$place\n\nЗаново запустятся только упавшие и отменённые задачи.",
                            "Повторить упавшие",
                        )
                    } else {
                        CiQuestion("Отменить пайплайн #$id?", "$place\n\nВсе незавершённые задачи остановятся.", "Отменить пайплайн")
                    }
                }
            }
            if (details.stages.isEmpty()) item(key = "no-jobs") { Muted("Задач в пайплайне нет") }
            details.stages.forEach { stage ->
                item(key = "stage-${stage.name}") { SectionTitle(stage.name) }
                items(stage.jobs, key = { it.job.id }) { job ->
                    val downstream = job.job.downstream
                    val open: (() -> Unit)? = when {
                        !job.trigger -> { { onOpenJob(job.job) } }
                        downstream != null -> { { onOpenPipeline(downstream) } }
                        else -> null
                    }
                    JobCard(job, open)
                }
            }
            if (!details.complete) item(key = "partial") { Muted("Задач очень много, показаны не все") }
        }
    }
}

@Composable
private fun PipelineHeader(pipeline: GlPipeline) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val (label, tone) = pipelineStatus(pipeline.status)
        Badge(label, tone)
        pipeline.name?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        pipeline.ref?.let { Text(refTitle(it), style = MaterialTheme.typography.titleMedium) }
        Muted(listOfNotNull(pipeline.user?.name, pipeline.source?.let(::pipelineSource), pipeline.sha?.take(8)).joinToString(" · "))
        Muted(
            listOfNotNull(
                "создан ${formatDate(pipeline.createdAt)}",
                pipeline.duration?.let { "длился ${formatDuration(it)}" },
            ).joinToString(" · "),
        )
        pipeline.yamlErrors?.takeIf { it.isNotBlank() }?.let {
            Text("Ошибка в настройке CI: $it", color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobCard(item: PipelineJob, onClick: (() -> Unit)?) {
    val job = item.job
    ListCard(onClick) {
        Text(job.name, style = MaterialTheme.typography.titleSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val (label, tone) = jobStatus(job.status, job.allowFailure)
            Badge(label, tone)
            if (item.trigger) Badge("Запускает пайплайн", Tone.Gray)
        }
        val facts = listOfNotNull(
            job.duration?.let(::formatDuration),
            job.failureReason?.let(::failureReason),
            if (item.attempts > 1) "попыток: ${item.attempts}" else null,
        )
        if (facts.isNotEmpty()) Muted(facts.joinToString(" · "))
    }
}

/** Задача и её лог. Лог открывается с конца, потому что причина падения обычно там. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobScreen(viewModel: JobViewModel, id: Long, onBack: () -> Unit, onOpenJob: (GlJob) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val prefs = remember { DiffPrefs(context) }
    val job = state.data?.job
    val log = state.data?.log
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var match by rememberSaveable { mutableStateOf(0) }
    // Пока пользователь внизу, новые строки идущей задачи прокручиваются сами.
    var follow by rememberSaveable { mutableStateOf(true) }
    val matches = remember(log, query, searching) {
        if (searching) log?.find(query.trim()).orEmpty() else emptyList()
    }
    fun show(line: Int) {
        follow = false
        scope.launch { listState.scrollToItem(line) }
    }
    fun openMatch(index: Int) {
        if (matches.isEmpty()) return
        match = index.mod(matches.size)
        show(matches[match])
    }

    PollWhileVisible(viewModel)
    val created by viewModel.created.collectAsStateWithLifecycle()
    LaunchedEffect(created) {
        created?.let {
            viewModel.openedCreated()
            onOpenJob(it)
        }
    }
    LaunchedEffect(log) {
        if (log == null || log.lines.isEmpty()) return@LaunchedEffect
        // Высота списка меняется после первого показа, при повороте и с клавиатурой: конец лога должен остаться виден.
        snapshotFlow { listState.layoutInfo.viewportSize }.collect {
            if (follow) listState.scrollToItem(log.lines.lastIndex)
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.drop(1).filter { !it }.collect {
            follow = !listState.canScrollForward || (follow && !listState.lastScrolledBackward)
        }
    }
    // Новый запрос сразу показывает первое совпадение; обновление лога место не меняет.
    LaunchedEffect(query, searching) {
        matches.getOrNull(match)?.let(::show)
    }

    Scaffold(
        topBar = {
            Column {
                BackTopBar(job?.name ?: "Задача #$id", onBack) {
                    TextButton(onClick = { searching = !searching }) { Text(if (searching) "Закрыть поиск" else "Поиск") }
                    JobMenu(prefs, job?.webUrl?.takeIf { it.startsWith("https://") })
                }
                job?.let {
                    JobSummary(it)
                    Box(Modifier.padding(horizontal = 16.dp)) {
                        CiButtons(viewModel.action, jobActions(it.status), viewModel::act) { action -> jobQuestion(it, action) }
                    }
                }
                if (searching) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        SearchField(query, "Поиск в логе", Modifier.weight(1f)) {
                            query = it
                            match = 0
                        }
                        BarButton(Icons.Default.KeyboardArrowUp, "Предыдущее совпадение", { openMatch(match - 1) }.takeIf { matches.isNotEmpty() })
                        BarButton(Icons.Default.KeyboardArrowDown, "Следующее совпадение", { openMatch(match + 1) }.takeIf { matches.isNotEmpty() })
                    }
                    if (query.isNotBlank()) {
                        Muted(
                            if (matches.isEmpty()) "Не найдено" else "Совпадение ${match + 1} из ${matches.size}",
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                HorizontalDivider()
            }
        },
        bottomBar = {
            if (log != null && log.lines.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Muted("Строк: ${log.lines.size}", Modifier.weight(1f))
                        TextButton(onClick = { show(0) }) { Text("В начало") }
                        TextButton(onClick = {
                            show(log.lines.lastIndex)
                            follow = true
                        }) { Text("В конец") }
                    }
                }
            }
        },
        modifier = Modifier.imePadding(),
    ) { padding ->
        if (log == null || log.lines.isEmpty()) {
            RefreshableList(
                loading = state.data == null && state.error == null,
                refreshing = state.refreshing,
                error = state.error ?: state.data?.logError,
                onRefresh = viewModel::refresh,
                padding = padding,
            ) {
                if (job != null && state.data?.logError == null) {
                    item(key = "no-log") {
                        Muted(if (job.startedAt == null) "Задача не запускалась, лога нет" else "Лог пустой или уже удалён")
                    }
                }
            }
            return@Scaffold
        }
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column {
                val problem = state.error
                if (problem != null) {
                    Text(
                        "Не удалось обновить: $problem",
                        color = Tone.Red.color(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                if (log.skipped > 0) {
                    Muted(
                        "Показан конец лога, начало пропущено: ${log.skipped / 1024} КБ",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                val style = codeStyle(prefs.fontSize)
                val colors = LogColor.entries.associateWith { it.tone().color() }
                val current = matches.getOrNull(match)
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(log.lines) { index, line ->
                        LogRow(line, style, colors, highlighted = index == current)
                    }
                }
            }
        }
    }
}

private class CiQuestion(val title: String, val text: String, val confirm: String)

private fun jobQuestion(job: GlJob, action: CiAction): CiQuestion {
    val place = listOfNotNull(
        "Этап ${job.stage}",
        (job.ref ?: job.pipeline?.ref)?.let(::refTitle),
        job.pipeline?.sha?.take(8),
    ).joinToString(" · ")
    // Название задачи не говорит точно, что она делает, поэтому предупреждение есть всегда.
    val warning = "Если задача разворачивает приложение или меняет данные, это произойдёт на самом деле."
    return when (action) {
        CiAction.Run -> CiQuestion("Запустить «${job.name}»?", "$place\n\n$warning", "Запустить")
        CiAction.Retry -> CiQuestion("Повторить «${job.name}»?", "$place\n\nБудет создана новая попытка. $warning", "Повторить")
        CiAction.Cancel -> CiQuestion("Отменить «${job.name}»?", place, "Отменить задачу")
    }
}

/** Кнопки CI: каждая сначала показывает вопрос. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CiButtons(
    write: WriteAction,
    actions: List<CiAction>,
    onAct: (CiAction) -> Unit,
    question: (CiAction) -> CiQuestion,
) {
    val state by write.state.collectAsStateWithLifecycle()
    var asked by remember { mutableStateOf<CiAction?>(null) }
    if (actions.isEmpty() && state.error == null && !state.busy) return
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEach { action ->
                OutlinedButton(onClick = { asked = action }, enabled = !state.busy) { Text(question(action).confirm) }
            }
        }
        if (state.busy) Muted("Ждём ответа GitLab…")
        state.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
    }
    asked?.let { action ->
        val shown = question(action)
        ConfirmDialog(shown.title, shown.text, shown.confirm, onDismiss = { asked = null }) { onAct(action) }
    }
}

private fun JobLog.find(query: String): List<Int> =
    if (query.isEmpty()) emptyList() else lines.indices.filter { lines[it].text.contains(query, ignoreCase = true) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobSummary(job: GlJob) {
    FlowRow(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val (label, tone) = jobStatus(job.status, job.allowFailure)
        Badge(label, tone)
        val facts = listOfNotNull(
            job.stage.ifEmpty { null },
            job.duration?.let(::formatDuration),
            job.failureReason?.let(::failureReason),
        )
        Muted(facts.joinToString(" · "))
    }
}

@Composable
private fun JobMenu(prefs: DiffPrefs, webUrl: String?) {
    var open by remember { mutableStateOf(false) }
    val openInBrowser = rememberBrowser()
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Вид") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            FontItems(prefs)
            if (webUrl != null) {
                DropdownMenuItem(
                    text = { Text("Открыть в браузере") },
                    onClick = {
                        open = false
                        openInBrowser(webUrl)
                    },
                )
            }
        }
    }
}

@Composable
private fun LogRow(line: LogLine, style: TextStyle, colors: Map<LogColor, Color>, highlighted: Boolean) {
    val text = remember(line, colors) { styled(line, colors) }
    Text(
        text = text,
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (highlighted) Tone.Amber.color().copy(alpha = 0.25f) else Color.Transparent)
            .padding(horizontal = 12.dp),
    )
}

private const val MAX_LOG_COLUMNS = 2000

/** Очень длинные строки обрезаются: иначе одна строка заняла бы десятки экранов. */
private fun styled(line: LogLine, colors: Map<LogColor, Color>): AnnotatedString = buildAnnotatedString {
    val shown = line.text.take(MAX_LOG_COLUMNS)
    append(shown)
    line.spans.filter { it.start < shown.length }.forEach { span ->
        val color = span.color?.let(colors::getValue) ?: Color.Unspecified
        val weight = if (span.bold) FontWeight.Bold else null
        addStyle(SpanStyle(color = color, fontWeight = weight), span.start, minOf(span.end, shown.length))
    }
    if (shown.length < line.text.length) append(" … ещё знаков: ${line.text.length - shown.length}")
}

private fun LogColor.tone() = when (this) {
    LogColor.Red -> Tone.Red
    LogColor.Green -> Tone.Green
    LogColor.Yellow -> Tone.Amber
    LogColor.Blue -> Tone.Blue
    LogColor.Gray -> Tone.Gray
}
