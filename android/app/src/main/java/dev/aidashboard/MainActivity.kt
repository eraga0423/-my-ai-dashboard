package dev.aidashboard

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.aidashboard.data.Repository
import dev.aidashboard.ui.AppTheme
import dev.aidashboard.ui.LoginScreen
import dev.aidashboard.ui.LoginViewModel
import dev.aidashboard.ui.PollingViewModel
import dev.aidashboard.ui.TaskScreen
import dev.aidashboard.ui.TasksScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as App).repository
        setContent { AppTheme { AppRoot(repository) } }
    }
}

@Composable
private fun AppRoot(repository: Repository) {
    val session by repository.session.collectAsStateWithLifecycle()
    if (session == null) {
        LoginScreen(viewModel { LoginViewModel(repository) })
        return
    }
    // Вместе с навигацией при выходе уничтожаются и загруженные данные экранов.
    val nav = rememberNavController()
    NavHost(nav, startDestination = "tasks") {
        composable("tasks") {
            TasksScreen(
                viewModel = viewModel { PollingViewModel(repository::tasks) },
                onOpen = { id -> nav.navigate("task/$id") { launchSingleTop = true } },
                onLogout = repository::logout,
            )
        }
        composable("task/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            TaskScreen(
                viewModel = viewModel { PollingViewModel { repository.task(id) } },
                taskId = id,
                onBack = { nav.popBackStack("tasks", inclusive = false) },
            )
        }
    }
}
