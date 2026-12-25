package dev.aidashboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.DiffLine
import dev.aidashboard.data.FileDiff
import dev.aidashboard.data.FileStatus
import dev.aidashboard.data.GlDiscussion
import dev.aidashboard.data.Language
import dev.aidashboard.data.LineKey
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.TokenKind
import dev.aidashboard.data.foldContext
import dev.aidashboard.data.languageOf
import kotlinx.coroutines.launch

/** Обсуждения строк. [onComment] вызывается долгим нажатием на строку файла. */
class DiffComments(
    val threads: Map<LineKey, List<GlDiscussion>>,
    val onComment: (FileDiff, DiffLine) -> Unit,
    val card: @Composable (GlDiscussion) -> Unit,
)

/** Изменения без обсуждений; открытый файл хранится здесь же. */
@Composable
fun DiffHost(loader: PagedLoader<FileDiff>, webUrl: String?, list: @Composable (onOpen: (FileDiff) -> Unit) -> Unit) {
    var openPath by rememberSaveable { mutableStateOf<String?>(null) }
    DiffHost(loader, webUrl, openPath, { openPath = it }, null, list)
}

/**
 * Показывает [list], а поверх него — открытый файл. Позиции списка и каждого файла
 * сохраняются при возврате и повороте экрана.
 */
@Composable
fun DiffHost(
    loader: PagedLoader<FileDiff>,
    webUrl: String?,
    openPath: String?,
    onOpenPath: (String?) -> Unit,
    comments: DiffComments?,
    list: @Composable (onOpen: (FileDiff) -> Unit) -> Unit,
) {
    val state by loader.state.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    val context = LocalContext.current
    val prefs = remember { DiffPrefs(context) }
    val index = state.items.indexOfFirst { it.path == openPath }
    if (index < 0) {
        if (openPath != null) {
            // Файл может быть на ещё не загруженной странице списка.
            LaunchedEffect(openPath, state) {
                when {
                    state.loading || state.error != null -> Unit
                    !state.loaded -> loader.start()
                    state.next != null -> loader.more()
                    else -> onOpenPath(null)
                }
            }
        }
        holder.SaveableStateProvider("list") { list { onOpenPath(it.path) } }
        return
    }
    BackHandler { onOpenPath(null) }
    LaunchedEffect(index, state.items.size) { if (index == state.items.lastIndex) loader.more() }
    val file = state.items[index]
    holder.SaveableStateProvider("file:${file.path}") {
        FileScreen(
            file = file,
            position = "${index + 1} из ${state.items.size}${if (state.next != null) "+" else ""}",
            prefs = prefs,
            webUrl = webUrl,
            comments = comments,
            onBack = { onOpenPath(null) },
            onPrevious = state.items.getOrNull(index - 1)?.let { { onOpenPath(it.path) } },
            onNext = state.items.getOrNull(index + 1)?.let { { onOpenPath(it.path) } },
        )
    }
}

/** Список изменённых файлов с поиском по пути и сводкой. */
@Composable
fun FileList(
    loader: PagedLoader<FileDiff>,
    padding: PaddingValues,
    empty: String,
    onRefresh: () -> Unit,
    onOpen: (FileDiff) -> Unit,
    header: LazyListScope.() -> Unit = {},
) {
    val state by loader.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val more = state.next != null
    PagedList(loader, padding, empty, onRefresh, header) { files ->
        if (files.isEmpty()) return@PagedList
        item(key = "files-summary") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Muted(if (more) "Загружено файлов: ${files.size}, есть ещё" else "Файлов: ${files.size}")
                Counters(files.sumOf { it.added }, files.sumOf { it.removed })
            }
        }
        if (files.size > SEARCH_FROM || more) {
            item(key = "files-search") {
                SearchField(query, if (more) "Поиск по загруженным файлам" else "Поиск по файлам") { query = it }
            }
        }
        val found = files.filter { it.path.contains(query.trim(), ignoreCase = true) }
        if (found.isEmpty()) item(key = "files-none") { Muted("Файлы не найдены") }
        items(found, key = { "file-${it.path}" }) { file -> FileCard(file) { onOpen(file) } }
    }
}

private const val SEARCH_FROM = 5

@Composable
private fun FileCard(file: FileDiff, onClick: () -> Unit) {
    ListCard(onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(file.status.letter, file.status.tone())
            Column(Modifier.weight(1f)) {
                // Новая папка в git status заканчивается косой чертой.
                val path = file.path.trimEnd('/')
                Text(file.path.removePrefix(path.substringBeforeLast('/', "")).removePrefix("/"), style = MaterialTheme.typography.titleSmall)
                path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { Muted(it) }
                if (file.status == FileStatus.Renamed) Muted("было: ${file.oldPath}")
            }
            if (file.unavailable == null) Counters(file.added, file.removed)
        }
        file.unavailable?.let { Muted(it) }
    }
}

@Composable
private fun Counters(added: Int, removed: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("+$added", color = Tone.Green.color(), style = MaterialTheme.typography.bodySmall)
        Text("−$removed", color = Tone.Red.color(), style = MaterialTheme.typography.bodySmall)
    }
}

private fun FileStatus.tone() = when (this) {
    FileStatus.Added -> Tone.Green
    FileStatus.Modified -> Tone.Blue
    FileStatus.Deleted -> Tone.Red
    FileStatus.Renamed -> Tone.Amber
}

@Composable
private fun FileScreen(
    file: FileDiff,
    position: String,
    prefs: DiffPrefs,
    webUrl: String?,
    comments: DiffComments?,
    onBack: () -> Unit,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
) {
    var folded by rememberSaveable { mutableStateOf(false) }
    val lines = remember(file, folded) { if (folded) foldContext(file.lines) else file.lines }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hunks = remember(lines) { lines.indices.filter { lines[it].kind == LineKind.Hunk } }
    val previousHunk by remember(hunks) {
        derivedStateOf { hunks.lastOrNull { it < listState.firstVisibleItemIndex } }
    }
    val nextHunk by remember(hunks) {
        derivedStateOf { hunks.firstOrNull { it > listState.firstVisibleItemIndex }.takeIf { listState.canScrollForward } }
    }

    Scaffold(
        topBar = {
            Column {
                BackTopBar(file.path.trimEnd('/').substringAfterLast('/'), onBack) {
                    ViewMenu(prefs, folded) { folded = !folded }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge(file.status.label, file.status.tone())
                    Column(Modifier.weight(1f)) {
                        if (file.status == FileStatus.Renamed) Muted("${file.oldPath} →")
                        Muted(file.path)
                    }
                    if (file.unavailable == null) Counters(file.added, file.removed)
                }
                if (comments != null && file.unavailable == null) {
                    Muted("Удерживайте строку, чтобы написать к ней комментарий", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                }
                HorizontalDivider()
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BarButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Предыдущий файл", onPrevious)
                    Muted(position)
                    BarButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующий файл", onNext)
                    Row(Modifier.weight(1f), Arrangement.End) {
                        fun jump(index: Int?): (() -> Unit)? =
                            index?.let { { scope.launch { listState.animateScrollToItem(it) } } }
                        BarButton(Icons.Default.KeyboardArrowUp, "Предыдущее изменение", jump(previousHunk))
                        BarButton(Icons.Default.KeyboardArrowDown, "Следующее изменение", jump(nextHunk))
                    }
                }
            }
        },
    ) { padding ->
        if (file.unavailable != null) {
            Unavailable(file.unavailable, webUrl, Modifier.padding(padding))
            return@Scaffold
        }
        val language = remember(file.path) { languageOf(file.path) }
        val style = codeStyle(prefs.fontSize)
        val digits = remember(file) {
            file.lines.maxOf { maxOf(it.old ?: 0, it.new ?: 0) }.toString().length.coerceAtLeast(2)
        }
        val scroll = rememberScrollState()
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val screen = maxWidth
            val content = if (prefs.wrap) screen else maxOf(screen, codeWidth(lines, digits, style))
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .then(if (prefs.wrap) Modifier else Modifier.horizontalScroll(scroll))
                    .width(content)
                    .fillMaxHeight(),
            ) {
                val scrolled = { if (prefs.wrap) 0 else scroll.value }
                items(lines) { line ->
                    val code = line.kind != LineKind.Hunk && line.kind != LineKind.Note
                    val onComment = comments?.takeIf { code }?.let { { it.onComment(file, line) } }
                    val threads = comments?.takeIf { code }?.threads?.get(LineKey(file.path, line.old, line.new)).orEmpty()
                    Column {
                        DiffRow(line, language, digits, style, prefs.wrap, onComment, scrolled)
                        // Карточки занимают ширину экрана, а не самой длинной строки.
                        threads.forEach { thread ->
                            Box(
                                Modifier
                                    .graphicsLayer { translationX = scrolled().toFloat() }
                                    .width(screen)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) { comments?.card?.invoke(thread) }
                        }
                    }
                }
            }
        }
    }
}

/** Ширина самой длинной строки: шрифт моноширинный, поэтому достаточно посчитать знаки. */
@Composable
private fun codeWidth(lines: List<DiffLine>, digits: Int, style: TextStyle) = with(LocalDensity.current) {
    val measurer = rememberTextMeasurer()
    val char = remember(style, this) { measurer.measure("0".repeat(100), style, softWrap = false).size.width / 100f }
    val columns = remember(lines) {
        // Иероглифы и эмодзи занимают две позиции.
        lines.maxOfOrNull { line -> displayText(line.text).sumOf { if (it.code >= 0x1100) 2L else 1L } } ?: 0
    }
    ((columns + digits * 2 + 5) * char).toDp()
}

@Composable
fun BarButton(icon: ImageVector, label: String, onClick: (() -> Unit)?) {
    IconButton(onClick = { onClick?.invoke() }, enabled = onClick != null) { Icon(icon, contentDescription = label) }
}

@Composable
private fun ViewMenu(prefs: DiffPrefs, folded: Boolean, onFold: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Вид") }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(
            text = { Text("Переносить строки") },
            onClick = prefs::toggleWrap,
            trailingIcon = { Checkbox(prefs.wrap, onCheckedChange = null) },
        )
        DropdownMenuItem(
            text = { Text("Только изменения") },
            onClick = onFold,
            trailingIcon = { Checkbox(folded, onCheckedChange = null) },
        )
        FontItems(prefs)
    }
}

@Composable
fun FontItems(prefs: DiffPrefs) {
    DropdownMenuItem(
        text = { Text("Крупнее шрифт") },
        onClick = { prefs.resize(1) },
        enabled = prefs.fontSize < DiffPrefs.FONT_SIZES.last,
    )
    DropdownMenuItem(
        text = { Text("Мельче шрифт") },
        onClick = { prefs.resize(-1) },
        enabled = prefs.fontSize > DiffPrefs.FONT_SIZES.first,
    )
}

@Composable
private fun Unavailable(reason: String, webUrl: String?, modifier: Modifier) {
    val openInBrowser = rememberBrowser()
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(reason)
        webUrl?.let { url -> TextButton(onClick = { openInBrowser(url) }) { Text("Открыть в браузере") } }
    }
}

private const val MAX_COLUMNS = 1000

/** Очень длинные строки (минифицированный код) обрезаются: иначе их не отрисовать. */
private fun displayText(text: String): String {
    val shown = if (text.length > MAX_COLUMNS) {
        text.take(MAX_COLUMNS) + " … ещё знаков: ${text.length - MAX_COLUMNS}"
    } else {
        text
    }
    return shown.replace("\t", "    ").removeSuffix("\r")
}

fun codeStyle(size: Int) =
    TextStyle(fontFamily = FontFamily.Monospace, fontSize = size.sp, lineHeight = (size * 1.45f).sp)

@Composable
private fun DiffRow(
    line: DiffLine,
    language: Language?,
    digits: Int,
    style: TextStyle,
    wrap: Boolean,
    onComment: (() -> Unit)?,
    scrolled: () -> Int,
) {
    val tone = when (line.kind) {
        LineKind.Added -> Tone.Green
        LineKind.Removed -> Tone.Red
        LineKind.Hunk -> Tone.Blue
        LineKind.Context, LineKind.Note -> null
    }
    val surface = MaterialTheme.colorScheme.background
    val background = tone?.color()?.copy(alpha = 0.14f)?.compositeOver(surface) ?: surface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .background(background)
            .then(if (onComment != null) Modifier.commentable(onComment) else Modifier),
    ) {
        val service = line.kind == LineKind.Hunk || line.kind == LineKind.Note
        val sign = when (line.kind) {
            LineKind.Added -> "+"
            LineKind.Removed -> "−"
            else -> " "
        }
        // Номера и знак остаются на месте при горизонтальной прокрутке.
        Text(
            text = "${line.old.padded(digits)} ${line.new.padded(digits)} $sign ",
            color = tone?.color() ?: muted,
            style = style,
            softWrap = false,
            modifier = Modifier
                .zIndex(1f)
                .graphicsLayer { translationX = scrolled().toFloat() }
                .background(background),
        )
        Text(
            text = if (service) AnnotatedString(displayText(line.text)) else highlighted(displayText(line.text), language),
            color = if (service) muted else MaterialTheme.colorScheme.onSurface,
            style = style,
            softWrap = wrap,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Без clickable: он расширил бы зону каждой строки до 48 dp, соседние строки перекрылись бы,
 * и программы чтения с экрана перестали бы их видеть.
 */
@Composable
private fun Modifier.commentable(onComment: () -> Unit): Modifier {
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(onComment)
    return this
        .semantics(mergeDescendants = true) {
            onLongClick("Написать комментарий") {
                current()
                true
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(onLongPress = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                current()
            })
        }
}

private fun Int?.padded(digits: Int) = (this?.toString() ?: "").padStart(digits)

@Composable
private fun highlighted(text: String, language: Language?): AnnotatedString {
    val colors = mapOf(
        TokenKind.Keyword to Tone.Blue.color(),
        TokenKind.Text to Tone.Amber.color(),
        TokenKind.Comment to MaterialTheme.colorScheme.onSurfaceVariant,
        TokenKind.Number to numberColor(),
    )
    return remember(text, language, colors) {
        buildAnnotatedString {
            append(text)
            language?.tokens(text)?.forEach { addStyle(SpanStyle(color = colors.getValue(it.kind)), it.start, it.end) }
        }
    }
}

@Composable
private fun numberColor(): Color =
    if (isSystemInDarkTheme()) Color(0xFFC4B5FD) else Color(0xFF6D28D9)
