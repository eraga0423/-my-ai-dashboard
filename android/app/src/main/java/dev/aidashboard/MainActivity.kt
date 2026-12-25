package dev.aidashboard

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.Repository
import dev.aidashboard.data.Session
import dev.aidashboard.data.parseMrUrl
import dev.aidashboard.ui.AppTheme
import dev.aidashboard.ui.CommitScreen
import dev.aidashboard.ui.CommitViewModel
import dev.aidashboard.ui.ConnectViewModel
import dev.aidashboard.ui.GitLabConnectScreen
import dev.aidashboard.ui.GitLabHomeScreen
import dev.aidashboard.ui.GitLabHomeViewModel
import dev.aidashboard.ui.LoginScreen
import dev.aidashboard.ui.LoginViewModel
import dev.aidashboard.ui.MrScreen
import dev.aidashboard.ui.MrViewModel
import dev.aidashboard.ui.PollingViewModel
import dev.aidashboard.ui.ProjectScreen
import dev.aidashboard.ui.ProjectViewModel
import dev.aidashboard.ui.TaskScreen
import dev.aidashboard.ui.TasksScreen
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        setContent { AppTheme { AppRoot(app.repository, app.gitLab) } }
    }
}

@Composable
private fun AppRoot(repository: Repository, gitLab: GitLabRepository) {
    val session by repository.session.collectAsStateWithLifecycle()
    if (session == null) {
        LoginScreen(viewModel { LoginViewModel(repository) })
        return
    }
    // Вместе с навигацией при выходе уничтожаются и загруженные данные экранов.
    val nav = rememberNavController()
    NavHost(nav, startDestination = TASKS) {
        composable(TASKS) {
            TasksScreen(
                viewModel = viewModel { PollingViewModel(repository::tasks) },
                onOpen = { id -> nav.open("task/$id") },
                onLogout = repository::logout,
                bottomBar = { BottomBar(nav, TASKS) },
            )
        }
        composable("task/{id}") { entry ->
            val id = entry.argument("id")
            TaskScreen(
                viewModel = viewModel { PollingViewModel { repository.task(id) } },
                taskId = id,
                onBack = { nav.back(entry) },
                onOpenMr = { url ->
                    val ref = gitLab.session.value?.let { parseMrUrl(url, it.server) }
                    ref?.let { nav.openMr(it.project, it.iid) }
                    ref != null
                },
            )
        }
        gitLabScreens(nav, gitLab)
    }
}

private const val TASKS = "tasks"
private const val GITLAB = "gitlab"

private fun NavGraphBuilder.gitLabScreens(nav: NavController, gitLab: GitLabRepository) {
    composable(GITLAB) {
        GitLabGate(nav, gitLab) { session ->
            GitLabHomeScreen(
                viewModel = viewModel(key = session.key()) { GitLabHomeViewModel(gitLab) },
                username = session.username,
                onOpenMr = { nav.openMr("${it.projectId}", it.iid) },
                onOpenProject = { nav.open("gitlab/project/${it.id}/${Uri.encode(it.path)}") },
                onDisconnect = gitLab::disconnect,
                bottomBar = { BottomBar(nav, GITLAB) },
            )
        }
    }
    composable("gitlab/project/{project}/{title}") { entry ->
        val project = entry.argument("project")
        GitLabGate(nav, gitLab) { session ->
            ProjectScreen(
                viewModel = viewModel(key = session.key()) { ProjectViewModel(gitLab, project) },
                title = entry.argument("title"),
                onBack = { nav.back(entry) },
                onOpenMr = { nav.openMr(project, it.iid) },
                onOpenCommit = { nav.openCommit(project, it) },
            )
        }
    }
    composable("gitlab/mr/{project}/{iid}") { entry ->
        val project = entry.argument("project")
        val iid = entry.argument("iid").toLong()
        GitLabGate(nav, gitLab) { session ->
            MrScreen(
                viewModel = viewModel(key = session.key()) { MrViewModel(gitLab, project, iid) },
                iid = iid,
                onBack = { nav.back(entry) },
                onOpenCommit = { nav.openCommit(project, it) },
            )
        }
    }
    composable("gitlab/commit/{project}/{sha}") { entry ->
        val sha = entry.argument("sha")
        GitLabGate(nav, gitLab) { session ->
            CommitScreen(
                viewModel = viewModel(key = session.key()) { CommitViewModel(gitLab, entry.argument("project"), sha) },
                title = sha.take(8),
                onBack = { nav.back(entry) },
            )
        }
    }
}

/** Без действующего токена вместо любого экрана GitLab показывается подключение. */
@Composable
private fun GitLabGate(nav: NavController, gitLab: GitLabRepository, content: @Composable (Session) -> Unit) {
    val session by gitLab.session.collectAsStateWithLifecycle()
    val current = session
    if (current != null) {
        content(current)
    } else {
        // Отдельная модель на каждое отключение, чтобы показать его причину.
        val key = remember { UUID.randomUUID().toString() }
        GitLabConnectScreen(viewModel(key = key) { ConnectViewModel(gitLab) }) { BottomBar(nav, GITLAB) }
    }
}

@Composable
private fun BottomBar(nav: NavController, current: String) {
    NavigationBar {
        listOf(
            Triple(TASKS, "Задачи", Icons.AutoMirrored.Filled.List),
            Triple(GITLAB, "GitLab", Icons.Default.Share),
        ).forEach { (route, label, icon) ->
            NavigationBarItem(
                selected = route == current,
                onClick = {
                    nav.navigate(route) {
                        popUpTo(TASKS) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = { Icon(icon, contentDescription = null) },
                label = { Text(label) },
            )
        }
    }
}

/** Данные экранов не должны переходить к другому аккаунту GitLab. */
private fun Session.key() = "${hashCode()}"

private fun NavBackStackEntry.argument(name: String) = arguments?.getString(name).orEmpty()

/** Повторное нажатие во время анимации не должно закрыть ещё и предыдущий экран. */
private fun NavController.back(from: NavBackStackEntry) {
    if (currentBackStackEntry == from) popBackStack()
}

private fun NavController.open(route: String) = navigate(route) { launchSingleTop = true }

private fun NavController.openMr(project: String, iid: Long) = open("gitlab/mr/${Uri.encode(project)}/$iid")

private fun NavController.openCommit(project: String, commit: GlCommit) =
    open("gitlab/commit/${Uri.encode(project)}/${commit.id}")
