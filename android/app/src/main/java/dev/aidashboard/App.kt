package dev.aidashboard

import android.app.Application
import dev.aidashboard.data.CompareBases
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.HarnessApi
import dev.aidashboard.data.Repository
import dev.aidashboard.data.SessionStore

class App : Application() {
    val repository by lazy { Repository(SessionStore(this, "session"), HarnessApi()) }
    val gitLab by lazy { GitLabRepository(SessionStore(this, "gitlab"), GitLabApi(), CompareBases(this)) }
}
