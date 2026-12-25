package dev.aidashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.aidashboard.data.LinkResult

/** Ввод ссылки вручную. Буфер обмена читается только по нажатию «Вставить». */
@Composable
fun PasteLinkDialog(onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Открыть ссылку GitLab") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("MR, коммит, ветка или проект") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { clipboardText(context)?.let { text = it } }) { Text("Вставить") }
            }
        },
        confirmButton = {
            TextButton(onClick = { onOpen(text) }, enabled = text.isNotBlank()) { Text("Открыть") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** Объясняет, почему ссылку нельзя показать в приложении, и предлагает браузер. */
@Composable
fun LinkProblemDialog(problem: LinkResult, onDismiss: () -> Unit) {
    val openInBrowser = rememberBrowser()
    val (message, url) = when (problem) {
        is LinkResult.Open -> return
        is LinkResult.NoScreen -> if (problem.pipeline) {
            "Экрана для CI/CD в приложении пока нет." to problem.url
        } else {
            "Для этой страницы GitLab нет экрана в приложении." to problem.url
        }
        is LinkResult.OtherServer -> "Ссылка ведёт на ${problem.host}, а подключён другой GitLab." to problem.url
        LinkResult.NotFound -> "В тексте нет ссылки на GitLab." to null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Не удалось открыть здесь") },
        text = { Text(message) },
        confirmButton = {
            if (url != null) {
                TextButton(onClick = {
                    onDismiss()
                    openInBrowser(url)
                }) { Text("Открыть в браузере") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}
