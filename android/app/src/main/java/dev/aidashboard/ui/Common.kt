package dev.aidashboard.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.aidashboard.data.TestsSummary

@Composable
fun Badge(text: String, tone: Tone) {
    val color = tone.color()
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
fun TestsLine(tests: TestsSummary) {
    val parts = buildList {
        add("прошло ${tests.pass}")
        if (tests.fail > 0) add("упало ${tests.fail}")
        if (tests.skip > 0) add("пропущено ${tests.skip}")
        if (tests.notRun > 0) add("не запускалось ${tests.notRun}")
    }
    Text(
        "Тесты: " + parts.joinToString(", "),
        style = MaterialTheme.typography.bodySmall,
        color = if (tests.fail > 0) Tone.Red.color() else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun PollWhileVisible(viewModel: PollingViewModel<*>) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.poll() }
    }
}

/** Список с автообновлением, пока экран виден. */
@Composable
fun <T : Any> PollingList(
    viewModel: PollingViewModel<T>,
    padding: PaddingValues,
    content: LazyListScope.(T) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PollWhileVisible(viewModel)
    RefreshableList(
        loading = state.data == null && state.error == null,
        refreshing = state.refreshing,
        error = state.error,
        onRefresh = viewModel::refresh,
        padding = padding,
    ) { state.data?.let { content(it) } }
}

/** Постранично загружаемый список. */
@Composable
fun <T> PagedList(
    loader: PagedLoader<T>,
    padding: PaddingValues,
    empty: String,
    onRefresh: () -> Unit = loader::refresh,
    header: LazyListScope.() -> Unit = {},
    content: LazyListScope.(List<T>) -> Unit,
) {
    val state by loader.state.collectAsStateWithLifecycle()
    LaunchedEffect(loader) { loader.start() }
    RefreshableList(
        loading = state.loading && !state.loaded,
        refreshing = state.refreshing,
        error = state.error,
        onRefresh = onRefresh,
        padding = padding,
    ) {
        header()
        content(state.items)
        if (state.loaded && state.items.isEmpty()) {
            item(key = "empty") { Text(empty, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (state.next != null) {
            item(key = "more") {
                TextButton(onClick = loader::more, enabled = !state.loading, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.loading) "Загрузка…" else "Показать ещё")
                }
            }
        }
    }
}

/** Обновление жестом и сообщение об ошибке поверх прежних данных. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshableList(
    loading: Boolean,
    refreshing: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    padding: PaddingValues,
    content: LazyListScope.() -> Unit,
) {
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier
            .fillMaxSize()
            .padding(top = padding.calculateTopPadding()),
    ) {
        if (loading) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp + padding.calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (error != null) {
                item(key = "error") { ErrorRow(error, onRefresh) }
            }
            content()
        }
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** Открывает ссылку в браузере; без браузера на устройстве ничего не делает. */
@Composable
fun rememberBrowser(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { url ->
            // Приложение само умеет открывать ссылки gitlab.com, поэтому адресуем именно браузеру.
            val browser = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { selector = browser }
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
            }
        }
    }
}

fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

@Composable
private fun ErrorRow(message: String, onRetry: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Tone.Red.color().copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(message, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = onRetry) { Text("Повторить") }
    }
}
