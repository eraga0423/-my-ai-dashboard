package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aidashboard.data.GlDiffRefs
import dev.aidashboard.data.GlDiscussion
import dev.aidashboard.data.GlPosition

/** Действия с обсуждением; они открывают форму или подтверждение, а не отправляют запрос сразу. */
class ThreadActions(
    val onReply: (GlDiscussion) -> Unit,
    val onResolve: (GlDiscussion) -> Unit,
    val onOpenFile: ((String) -> Unit)? = null,
)

private enum class ThreadFilter(val title: String) { All("Все"), Open("Не решённые"), System("История MR") }

@Composable
fun DiscussionList(
    loader: PagedLoader<GlDiscussion>,
    refs: GlDiffRefs?,
    padding: PaddingValues,
    onRefresh: () -> Unit,
    onComment: () -> Unit,
    actions: ThreadActions,
) {
    val state by loader.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(ThreadFilter.All) }
    PagedList(
        loader = loader,
        padding = padding,
        empty = "Комментариев пока нет",
        onRefresh = onRefresh,
        header = {
            item(key = "write") {
                Button(onClick = onComment, modifier = Modifier.fillMaxWidth()) { Text("Написать комментарий") }
            }
            if (state.loaded) {
                item(key = "filter") {
                    val open = state.items.count { it.resolvable && !it.resolved }
                    val labels = ThreadFilter.entries.map { if (it == ThreadFilter.Open) "${it.title}: $open" else it.title }
                    Chips(labels, filter.ordinal, inset = 0.dp) { filter = ThreadFilter.entries[it] }
                }
            }
        },
    ) { discussions ->
        val shown = discussions.filter {
            when (filter) {
                ThreadFilter.All -> !it.system
                ThreadFilter.Open -> it.resolvable && !it.resolved
                ThreadFilter.System -> it.system
            }
        }
        if (shown.isEmpty() && discussions.isNotEmpty()) {
            item(key = "none") {
                Muted(if (state.next == null) "Здесь пусто" else "В загруженной части ничего нет, загрузите продолжение")
            }
        }
        items(shown, key = { it.id }) { ThreadCard(it, refs, actions) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThreadCard(discussion: GlDiscussion, refs: GlDiffRefs?, actions: ThreadActions) {
    ListCard(onClick = null) {
        val position = discussion.position
        val outdated = position != null && position.refs != refs
        if (position != null || discussion.resolvable) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (discussion.resolvable) {
                    if (discussion.resolved) Badge("Решено", Tone.Green) else Badge("Не решено", Tone.Amber)
                }
                if (outdated) Badge("К прежней версии", Tone.Gray)
            }
        }
        position?.let { Muted(placeTitle(it)) }
        discussion.notes.forEach { note ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Muted("${note.author?.name ?: "—"} · ${formatDate(note.createdAt)}")
                SelectionContainer { Text(note.body, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        if (!discussion.system) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { actions.onReply(discussion) }) { Text("Ответить") }
                if (discussion.resolvable) {
                    TextButton(onClick = { actions.onResolve(discussion) }) {
                        Text(if (discussion.resolved) "Открыть снова" else "Решить")
                    }
                }
                val open = actions.onOpenFile
                if (open != null && position != null && !outdated) {
                    TextButton(onClick = { open(position.path) }) { Text("К файлу") }
                }
            }
        }
    }
}

fun placeTitle(position: GlPosition): String {
    val line = when {
        position.newLine != null -> ", строка ${position.newLine}"
        position.oldLine != null -> ", удалённая строка ${position.oldLine}"
        else -> ""
    }
    return position.path + line
}

/** Форма не закрывается, пока GitLab не подтвердил отправку, поэтому набранный текст не теряется. */
@Composable
fun CommentDialog(
    title: String,
    place: String,
    state: ActionState,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        // Случайное касание мимо формы не должно стереть текст.
        onDismissRequest = { if (text.isBlank() && !state.busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(place)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Комментарий") },
                    enabled = !state.busy,
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.error?.let { Text(it, color = Tone.Red.color(), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSend(text.trim()) }, enabled = text.isNotBlank() && !state.busy) {
                Text(if (state.busy) "Отправляем…" else "Отправить")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.busy) { Text("Отмена") } },
    )
}
