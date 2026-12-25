package dev.aidashboard.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.AppEvent
import dev.aidashboard.data.EventKind
import dev.aidashboard.data.EventSource
import dev.aidashboard.data.Events
import kotlinx.coroutines.launch

private fun EventKind.badge(): Pair<String, Tone> = when (this) {
    EventKind.Done -> "Готово" to Tone.Green
    EventKind.Failed -> "Ошибка" to Tone.Red
    EventKind.Waiting -> "Ждёт" to Tone.Amber
    EventKind.Review -> "Ревью" to Tone.Blue
    EventKind.PipelinePassed -> "CI" to Tone.Green
    EventKind.PipelineFailed -> "CI" to Tone.Red
    EventKind.PipelineOther -> "CI" to Tone.Gray
    EventKind.Merged -> "MR" to Tone.Blue
    EventKind.Closed -> "MR" to Tone.Gray
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(
    events: Events,
    harnessConnected: Boolean,
    gitLabConnected: Boolean,
    onOpen: (AppEvent) -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val state by events.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val refresh: () -> Unit = {
        if (!refreshing) {
            refreshing = true
            scope.launch {
                try {
                    events.check()
                } finally {
                    refreshing = false
                }
            }
        }
    }
    val errors = state.errors
        .filterKeys { if (it == EventSource.Harness) harnessConnected else gitLabConnected }
        .map { (source, e) -> "${source.name}: ${errorText(e)}" }
    Scaffold(
        bottomBar = bottomBar,
        topBar = {
            TopAppBar(
                title = { Text("События") },
                actions = {
                    if (state.unread > 0) {
                        TextButton(onClick = { scope.launch { events.markAllRead() } }) { Text("Прочитать все") }
                    }
                },
            )
        },
    ) { padding ->
        RefreshableList(
            loading = state.checkedAt == null && state.checking && state.events.isEmpty(),
            refreshing = refreshing,
            error = errors.joinToString("\n").ifEmpty { null },
            onRefresh = refresh,
            padding = padding,
        ) {
            item(key = "about") {
                Muted(
                    when {
                        !harnessConnected && !gitLabConnected -> "Войдите в Harness или подключите GitLab, чтобы видеть события."
                        !harnessConnected -> "Harness не подключён: видны только события GitLab. $ONLY_OPEN"
                        !gitLabConnected -> "GitLab не подключён: видны только события задач. $ONLY_OPEN"
                        else -> ONLY_OPEN
                    },
                )
            }
            if (state.events.isEmpty() && state.checkedAt != null) {
                item(key = "empty") { Text("Новых событий нет") }
            }
            items(state.events, key = { it.id }) { event ->
                EventCard(event) {
                    scope.launch { events.markRead(event.id) }
                    onOpen(event)
                }
            }
        }
    }
}

private const val ONLY_OPEN = "Изменения проверяются раз в минуту, пока приложение открыто."

@Composable
private fun EventCard(event: AppEvent, onClick: () -> Unit) {
    ListCard(onClick) {
        val (label, tone) = event.kind.badge()
        Badge(if (event.read) label else "$label · новое", tone)
        Text(
            event.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (event.read) FontWeight.Normal else FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(event.text, style = MaterialTheme.typography.bodyMedium)
        Muted("${event.source.name} · замечено ${formatDate(event.at)}")
    }
}
