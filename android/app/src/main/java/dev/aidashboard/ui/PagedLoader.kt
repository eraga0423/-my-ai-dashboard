package dev.aidashboard.ui

import dev.aidashboard.data.Page
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class PagedState<T>(
    val items: List<T> = emptyList(),
    val next: Int? = null,
    val total: Int? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
)

class PagedLoader<T>(
    private val scope: CoroutineScope,
    private val key: (T) -> Any,
    private val load: suspend (page: Int) -> Page<T>,
) {
    private val _state = MutableStateFlow(PagedState<T>())
    val state: StateFlow<PagedState<T>> = _state
    private var job: Job? = null

    fun start() {
        if (!_state.value.loaded && !_state.value.loading) fetch(1)
    }

    fun refresh() = fetch(1)

    /** В отличие от [refresh] не оставляет на экране прежние данные. */
    fun reset() {
        job?.cancel()
        _state.value = PagedState()
        fetch(1)
    }

    fun more() {
        val current = _state.value
        if (!current.loading) current.next?.let(::fetch)
    }

    private fun fetch(page: Int) {
        job?.cancel()
        _state.update { it.copy(loading = true, refreshing = page == 1 && it.loaded, error = null) }
        job = scope.launch {
            try {
                val result = load(page)
                _state.update {
                    val before = if (page == 1) emptyList() else it.items
                    // Между запросами страниц список на сервере мог сдвинуться.
                    PagedState((before + result.items).distinctBy(key), result.next, result.total, loaded = true)
                }
            } catch (e: IOException) {
                _state.update { it.copy(loading = false, refreshing = false, error = errorText(e)) }
            }
        }
    }
}

/** Список с условием отбора на стороне GitLab. */
class QueryLoader<Q, T>(
    private val scope: CoroutineScope,
    initial: Q,
    key: (T) -> Any,
    load: suspend (query: Q, page: Int) -> Page<T>,
) {
    private val _query = MutableStateFlow(initial)
    val query: StateFlow<Q> = _query
    private var applied = initial
    private var job: Job? = null

    val pages = PagedLoader(scope, key) { page -> load(applied, page) }

    /** [delayMs] нужен при вводе текста, чтобы не отправлять запрос на каждую букву. */
    fun set(query: Q, delayMs: Long = 0) {
        if (query == _query.value) return
        _query.value = query
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            if (query != applied) {
                applied = query
                pages.reset()
            }
        }
    }
}
