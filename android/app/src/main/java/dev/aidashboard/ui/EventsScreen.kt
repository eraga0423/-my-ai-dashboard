package dev.aidashboard.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.Notifications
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
    notifications: Notifications,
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
            if (harnessConnected || gitLabConnected) {
                item(key = "notifications") { NotificationSwitch(notifications) }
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

private const val ONLY_OPEN = "Пока приложение открыто, изменения проверяются раз в минуту."

@Composable
private fun NotificationSwitch(notifications: Notifications) {
    val context = LocalContext.current
    val enabled by notifications.enabled.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(notifications.allowed()) }
    // Разрешение могли изменить в настройках телефона.
    LifecycleResumeEffect(notifications) {
        allowed = notifications.allowed()
        onPauseOrDispose {}
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = notifications.allowed()
    }
    val change: (Boolean) -> Unit = { on ->
        notifications.setEnabled(on)
        if (on && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    ListCard(onClick = null) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = enabled, role = Role.Switch, onValueChange = change),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Уведомления в фоне", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(checked = enabled, onCheckedChange = null)
        }
        Muted("Когда приложение закрыто, Android проверяет изменения примерно раз в 15 минут, а в режиме экономии — реже.")
        if (enabled && !allowed) {
            Text("Android не разрешает показывать уведомления.", color = Tone.Amber.color(), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                },
            ) { Text("Открыть настройки") }
        }
    }
}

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
