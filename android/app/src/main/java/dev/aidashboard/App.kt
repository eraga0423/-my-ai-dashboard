package dev.aidashboard

import android.app.Application
import dev.aidashboard.data.HarnessApi
import dev.aidashboard.data.Repository
import dev.aidashboard.data.SessionStore

class App : Application() {
    val repository by lazy { Repository(SessionStore(this), HarnessApi()) }
}
