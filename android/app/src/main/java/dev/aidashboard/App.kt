package dev.aidashboard

import android.app.Application
import dev.aidashboard.data.CompareBases
import dev.aidashboard.data.EventSource
import dev.aidashboard.data.Events
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.HarnessApi
import dev.aidashboard.data.Repository
import dev.aidashboard.data.SessionStore
import dev.aidashboard.ui.statusMeta
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    val repository by lazy { Repository(SessionStore(this, "session"), HarnessApi()) }
    val gitLab by lazy { GitLabRepository(SessionStore(this, "gitlab"), GitLabApi(), CompareBases(this)) }
    val events by lazy { Events(repository, gitLab, File(filesDir, "events.json")) { statusMeta(it).label } }

    /** Живёт вместе с приложением: удаление событий не должно прерваться при закрытии экрана. */
    private val scope = MainScope()

    fun logout() {
        repository.logout()
        scope.launch { events.forget(EventSource.Harness) }
    }

    fun disconnectGitLab() {
        gitLab.disconnect()
        scope.launch { events.forget(EventSource.GitLab) }
    }
}
