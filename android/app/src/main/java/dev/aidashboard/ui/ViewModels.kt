package dev.aidashboard.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.aidashboard.BuildConfig
import dev.aidashboard.data.ApiException
import dev.aidashboard.data.DataException
import dev.aidashboard.data.Repository
import dev.aidashboard.data.parseServerUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

fun errorText(e: IOException): String = when (e) {
    is ApiException -> when (e.code) {
        403 -> "Нет доступа: ${e.message}"
        404 -> "Не найдено или нет доступа"
        429 -> "Слишком много запросов. Подождите минуту и повторите."
        else -> "Ошибка сервера: ${e.message}"
    }
    is DataException -> e.message.orEmpty()
    is UnknownHostException -> "Сервер не найден. Проверьте адрес и интернет."
    is SocketTimeoutException -> "Сервер не ответил вовремя"
    is SSLException -> "Не удалось установить защищённое соединение"
    else -> e.message?.let { "Нет связи с сервером: $it" } ?: "Нет связи с сервером"
}

data class LoginState(val busy: Boolean = false, val error: String? = null)

class LoginViewModel(private val repository: Repository) : ViewModel() {
    val initialServer = repository.lastServer
    val initialUsername = repository.lastUsername

    private val _state = MutableStateFlow(
        LoginState(error = if (repository.sessionExpired) "Сессия истекла, войдите снова" else null),
    )
    val state: StateFlow<LoginState> = _state

    fun login(serverText: String, username: String, password: String) {
        if (_state.value.busy) return
        val server = parseServerUrl(serverText, allowLocalHttp = BuildConfig.DEBUG)
        if (server == null) {
            _state.value = LoginState(error = "Укажите адрес сервера с HTTPS, например harness.example.com")
            return
        }
        _state.value = LoginState(busy = true)
        viewModelScope.launch {
            _state.value = try {
                repository.login(server, username.trim(), password)
                LoginState()
            } catch (e: IOException) {
                val wrongCredentials = e is ApiException && e.code == 401
                LoginState(error = if (wrongCredentials) "Неверный логин или пароль" else errorText(e))
            }
        }
    }
}

data class LoadState<T>(val data: T? = null, val error: String? = null, val refreshing: Boolean = false)

/** Загружает данные экрана и обновляет их, пока экран виден и [active] допускает изменения. */
open class PollingViewModel<T : Any>(
    private val active: (T) -> Boolean = { true },
    private val load: suspend () -> T,
) : ViewModel() {
    private val _state = MutableStateFlow(LoadState<T>())
    val state: StateFlow<LoadState<T>> = _state
    private val loading = Mutex()

    /** Сколько ещё раз обновить данные, даже если они выглядят окончательными. */
    private var extraPolls = 0

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch { loadOnce() }
    }

    suspend fun poll() {
        while (true) {
            if (extraPolls > 0 || _state.value.data?.let(active) != false) {
                extraPolls = maxOf(0, extraPolls - 1)
                loadOnce()
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /** GitLab меняет статус не сразу, поэтому после действия данные обновляются ещё несколько раз. */
    protected suspend fun reloadAfterAction() {
        extraPolls = POLLS_AFTER_ACTION
        loadOnce()
    }

    // Запросы идут по очереди: ответ, начатый до действия, не должен заменить более свежий.
    private suspend fun loadOnce() = loading.withLock {
        try {
            val data = load()
            _state.value = LoadState(data = data)
        } catch (e: IOException) {
            // Прежние данные остаются на экране рядом с сообщением об ошибке.
            _state.update { it.copy(error = errorText(e), refreshing = false) }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 15_000L
        const val POLLS_AFTER_ACTION = 4
    }
}
