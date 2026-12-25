package dev.aidashboard.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.DataException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

/** [done] растёт после каждого выполненного действия: по нему экран узнаёт, что форму пора закрыть. */
data class ActionState(val busy: Boolean = false, val error: String? = null, val done: Int = 0)

/** Подтверждённое пользователем изменение в GitLab. Успех показывается только после ответа сервера. */
class WriteAction(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(ActionState())
    val state: StateFlow<ActionState> = _state

    fun run(errorText: (IOException) -> String = ::writeError, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                // Подтверждённое действие доводится до конца, даже если экран закрыли.
                withContext(NonCancellable) { block() }
                _state.update { ActionState(done = it.done + 1) }
            } catch (e: IOException) {
                _state.update { it.copy(busy = false, error = errorText(e)) }
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }
}

fun writeError(e: IOException): String = when (e) {
    is ApiException -> when (e.code) {
        401 -> "GitLab не разрешил это действие: не хватает прав в проекте или токен недействителен"
        403 -> "Недостаточно прав: нужны роль в проекте и токен со scope api (${e.message})"
        404 -> "Не найдено или нет доступа"
        405 -> "GitLab сейчас не разрешает это действие. Обновите экран и проверьте состояние."
        429 -> errorText(e)
        in 500..599 -> "Ошибка GitLab: ${e.message}. $UNKNOWN_RESULT"
        else -> "GitLab отклонил действие: ${e.message}"
    }
    is DataException -> if (e.cause is SerializationException) "${e.message}. $UNKNOWN_RESULT" else errorText(e)
    // Соединения не было, значит, запрос точно не дошёл.
    is UnknownHostException, is ConnectException -> errorText(e)
    else -> "${errorText(e).trimEnd('.')}. $UNKNOWN_RESULT"
}

private const val UNKNOWN_RESULT = "Действие могло выполниться: обновите экран, прежде чем повторять."

fun approvalError(e: IOException): String =
    if ((e as? ApiException)?.code == 409) {
        "В MR появились новые коммиты. Обновите экран и просмотрите изменения ещё раз."
    } else {
        writeError(e)
    }

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
