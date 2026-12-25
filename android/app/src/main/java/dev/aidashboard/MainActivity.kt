package dev.aidashboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.aidashboard.data.AppEvent
import dev.aidashboard.data.GitLabRepository
import dev.aidashboard.data.GitLabTarget
import dev.aidashboard.data.GlCommit
import dev.aidashboard.data.LinkResult
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.MergeRequest
import dev.aidashboard.data.MrTab
import dev.aidashboard.data.ProjectTab
import dev.aidashboard.data.RefTab
import dev.aidashboard.data.Repository
import dev.aidashboard.data.Session
import dev.aidashboard.data.parseGitLabLink
import dev.aidashboard.data.target
import dev.aidashboard.ui.AppTheme
import dev.aidashboard.ui.CommitScreen
import dev.aidashboard.ui.CommitViewModel
import dev.aidashboard.ui.ConnectViewModel
import dev.aidashboard.ui.EventsScreen
import dev.aidashboard.ui.GitLabConnectScreen
import dev.aidashboard.ui.GitLabHomeScreen
import dev.aidashboard.ui.GitLabHomeViewModel
import dev.aidashboard.ui.JobScreen
import dev.aidashboard.ui.JobViewModel
import dev.aidashboard.ui.LinkProblemDialog
import dev.aidashboard.ui.LiveMrStatus
import dev.aidashboard.ui.LinkedTasks
import dev.aidashboard.ui.LoginScreen
import dev.aidashboard.ui.LoginViewModel
import dev.aidashboard.ui.MrScreen
import dev.aidashboard.ui.MrViewModel
import dev.aidashboard.ui.NewMrScreen
import dev.aidashboard.ui.NewMrViewModel
import dev.aidashboard.ui.PipelineScreen
import dev.aidashboard.ui.PipelineViewModel
import dev.aidashboard.ui.PollingViewModel
import dev.aidashboard.ui.ProjectScreen
import dev.aidashboard.ui.ProjectViewModel
import dev.aidashboard.ui.RefScreen
import dev.aidashboard.ui.RefViewModel
import dev.aidashboard.ui.TaskScreen
import dev.aidashboard.ui.TasksScreen
import dev.aidashboard.ui.WorkspaceScreen
import dev.aidashboard.ui.WorkspaceViewModel
import kotlinx.coroutines.delay
import java.util.UUID

class MainActivity : ComponentActivity() {
    /** Текст со ссылкой, которую ещё не открыли: например, сначала нужно подключить GitLab. */
    private var link by mutableStateOf<String?>(null)

    /** Событие из уведомления; пустая строка — открыть весь список. */
    private var event by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        link = if (savedInstanceState != null) savedInstanceState.getString(LINK) else linkFrom(intent)
        val app = application as App
        event = if (savedInstanceState != null) null else eventFrom(intent)
        setContent { AppTheme { AppRoot(app, link, { link = it }, event) { event = null } } }
    }

    override fun onStart() {
        super.onStart()
        (application as App).run {
            visible = true
            notifications.clear()
        }
    }

    override fun onStop() {
        (application as App).visible = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        linkFrom(intent)?.let { link = it }
        eventFrom(intent)?.let { event = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(LINK, link)
    }

    private fun linkFrom(intent: Intent): String? {
        // При запуске из списка недавних система повторяет старый Intent.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }?.take(MAX_LINK_TEXT)
    }

    private fun eventFrom(intent: Intent): String? =
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) null else intent.getStringExtra(EVENT)

    companion object {
        private const val EVENT = "event"

        fun eventIntent(context: Context, event: String?): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EVENT, event.orEmpty())

        private const val LINK = "link"
        private const val MAX_LINK_TEXT = 4_000
    }
}

@Composable
private fun AppRoot(
    app: App,
    link: String?,
    onLink: (String?) -> Unit,
    event: String?,
    onEventOpened: () -> Unit,
) {
    val repository = app.repository
    val gitLab = app.gitLab
    val nav = rememberNavController()
    CheckEvents(app)
    NavHost(nav, startDestination = TASKS) {
        composable(TASKS) {
            HarnessGate(nav, repository) { session ->
                TasksScreen(
                    viewModel = viewModel(key = session.key()) { PollingViewModel(load = repository::tasks) },
                    onOpen = { id -> nav.open("task/$id") },
                    onLogout = app::logout,
                    bottomBar = { BottomBar(nav, TASKS) },
                )
            }
        }
        composable("task/{id}") { entry ->
            val id = entry.argument("id")
            HarnessGate(nav, repository) { session ->
                TaskScreen(
                    viewModel = viewModel(key = session.key()) { PollingViewModel { repository.task(id) } },
                    taskId = id,
                    onBack = { nav.back(entry) },
                    onOpenGit = { nav.open("task/${Uri.encode(id)}/git") },
                    onOpenMr = { url ->
                        val result = gitLab.session.value?.let { parseGitLabLink(url, it.server) }
                        (result as? LinkResult.Open)?.let { nav.open(it.target.route()) } != null
                    },
                    mrStatus = { mr -> MrStatus(gitLab, mr) },
                )
            }
        }
        composable("task/{id}/git") { entry ->
            val id = entry.argument("id")
            HarnessGate(nav, repository) { session ->
                WorkspaceScreen(
                    viewModel = viewModel(key = session.key()) { WorkspaceViewModel(repository, id) },
                    taskId = id,
                    onBack = { nav.back(entry) },
                )
            }
        }
        composable(EVENTS) {
            val harnessSession by repository.session.collectAsStateWithLifecycle()
            val gitLabSession by gitLab.session.collectAsStateWithLifecycle()
            EventsScreen(
                events = app.events,
                harnessConnected = harnessSession != null,
                gitLabConnected = gitLabSession != null,
                notifications = app.notifications,
                onOpen = { nav.openEvent(it) },
                bottomBar = { BottomBar(nav, EVENTS) },
            )
        }
        gitLabScreens(nav, app, linkPending = link != null, onLink)
    }
    if (event != null) {
        LaunchedEffect(event) {
            nav.navigate(EVENTS) {
                popUpTo(TASKS) { saveState = true }
                launchSingleTop = true
            }
            app.events.find(event)?.let {
                app.events.markRead(it.id)
                nav.openEvent(it)
            }
            onEventOpened()
        }
    }
    if (link != null) IncomingLink(nav, gitLab, link) { onLink(null) }
}

/** Проверяет изменения, пока приложение на экране; после входа или выхода — сразу. */
@Composable
private fun CheckEvents(app: App) {
    val harnessSession by app.repository.session.collectAsStateWithLifecycle()
    val gitLabSession by app.gitLab.session.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(harnessSession, gitLabSession, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                app.events.check()
                delay(EVENTS_INTERVAL_MS)
            }
        }
    }
}

@Composable
private fun MrStatus(gitLab: GitLabRepository, mr: MergeRequest) {
    val session by gitLab.session.collectAsStateWithLifecycle()
    val current = session ?: return
    val target = mr.target(current.server) ?: return
    val key = "mr:${current.key()}:${target.project}!${target.iid}"
    LiveMrStatus(
        viewModel(key = key) {
            PollingViewModel(active = { it.state == "opened" }) { gitLab.read { mergeRequest(it, target.project, target.iid) } }
        },
    )
}

@Composable
private fun MrTasks(repository: Repository, url: String?, onOpen: (String) -> Unit) {
    val session by repository.session.collectAsStateWithLifecycle()
    val current = session ?: return
    // Связь меняется редко: список задач загружается один раз, а после ошибки запрашивается снова.
    val tasks = viewModel(key = "tasks:${current.key()}") { PollingViewModel(active = { false }, load = repository::tasks) }
    LinkedTasks(tasks, url, onOpen)
}

/** Открывает ссылку, полученную через «Поделиться» или вставленную вручную. */
@Composable
private fun IncomingLink(nav: NavController, gitLab: GitLabRepository, link: String, onHandled: () -> Unit) {
    val session by gitLab.session.collectAsStateWithLifecycle()
    val server = session?.server ?: gitLab.lastServer.ifEmpty { "https://gitlab.com/" }
    val result = remember(link, server) { parseGitLabLink(link, server) }
    if (result !is LinkResult.Open) {
        LinkProblemDialog(result, onHandled)
        return
    }
    LaunchedEffect(result, session == null) {
        // «Назад» с открытого по ссылке экрана ведёт в GitLab, а не на вход в Harness.
        if (session == null || nav.currentDestination?.route == TASKS) nav.switchTab(GITLAB)
        if (session != null) {
            // Без launchSingleTop: иначе MR поверх другого MR показал бы данные прежнего.
            nav.navigate(result.target.route())
            onHandled()
        }
    }
}

private fun GitLabTarget.route(): String {
    val id = Uri.encode(project)
    return when (this) {
        is GitLabTarget.Project -> "gitlab/project/$id/$id?tab=${tab.name}"
        is GitLabTarget.Ref -> "gitlab/ref/$id?path=${Uri.encode(path)}&tab=${tab.name}"
        is GitLabTarget.Compare ->
            "gitlab/ref/$id?path=${Uri.encode(head)}&base=${Uri.encode(base)}&tab=${RefTab.Overview.name}"
        is GitLabTarget.Pipeline -> "gitlab/pipeline/$id/${this.id}"
        is GitLabTarget.Job -> "gitlab/job/$id/${this.id}"
        is GitLabTarget.MergeRequest -> "gitlab/mr/$id/$iid?tab=${tab.name}"
        is GitLabTarget.Commit -> "gitlab/commit/$id/$sha"
    }
}

private const val TASKS = "tasks"
private const val GITLAB = "gitlab"
private const val EVENTS = "events"
private const val EVENTS_INTERVAL_MS = 60_000L

private fun NavGraphBuilder.gitLabScreens(
    nav: NavController,
    app: App,
    linkPending: Boolean,
    onLink: (String) -> Unit,
) {
    val gitLab = app.gitLab
    composable(GITLAB) {
        GitLabGate(nav, gitLab, linkPending) { session ->
            GitLabHomeScreen(
                viewModel = viewModel(key = session.key()) { GitLabHomeViewModel(gitLab) },
                username = session.username,
                onOpenMr = { nav.openMr("${it.projectId}", it.iid) },
                onOpenProject = { nav.open("gitlab/project/${it.id}/${Uri.encode(it.path)}") },
                onOpenLink = onLink,
                onDisconnect = app::disconnectGitLab,
                bottomBar = { BottomBar(nav, GITLAB) },
            )
        }
    }
    composable("gitlab/project/{project}/{title}?tab={tab}") { entry ->
        val project = entry.argument("project")
        GitLabGate(nav, gitLab, linkPending) { session ->
            ProjectScreen(
                viewModel = viewModel(key = session.key()) { ProjectViewModel(gitLab, project) },
                title = entry.argument("title"),
                initialTab = entry.tab(ProjectTab.MergeRequests),
                onBack = { nav.back(entry) },
                onOpenMr = { nav.openMr(project, it.iid) },
                onCreateMr = { nav.openNewMr(project, "") },
                onOpenBranch = { nav.openRef(project, it.name) },
                onOpenTag = { nav.openRef(project, it.name) },
                onOpenCommit = { nav.openCommit(project, it) },
                onOpenPipeline = { nav.openPipeline(entry, project, it) },
            )
        }
    }
    // name — точное имя ветки или тега, path — путь из ссылки, где за именем может идти файл.
    composable("gitlab/ref/{project}?name={name}&path={path}&base={base}&tab={tab}") { entry ->
        val project = entry.argument("project")
        val name = entry.argument("name")
        val ref = name.ifEmpty { entry.argument("path") }
        GitLabGate(nav, gitLab, linkPending) { session ->
            RefScreen(
                viewModel = viewModel(key = session.key()) {
                    RefViewModel(gitLab, project, ref, exact = name.isNotEmpty(), entry.argument("base").ifEmpty { null })
                },
                title = ref,
                initialTab = entry.tab(RefTab.Overview),
                onBack = { nav.back(entry) },
                onOpenCommit = { nav.openCommit(project, it) },
                onOpenMr = { nav.openMr(project, it.iid) },
                onCreateMr = { nav.openNewMr(project, it) },
                onOpenPipeline = { nav.openPipeline(entry, project, it) },
            )
        }
    }
    composable("gitlab/pipeline/{project}/{id}") { entry ->
        val project = entry.argument("project")
        val id = entry.argument("id").toLong()
        GitLabGate(nav, gitLab, linkPending) { session ->
            PipelineScreen(
                viewModel = viewModel(key = session.key()) { PipelineViewModel(gitLab, project, id) },
                id = id,
                onBack = { nav.back(entry) },
                onOpenJob = { nav.open("gitlab/job/${Uri.encode(project)}/${it.id}") },
                onOpenPipeline = { nav.openPipeline(entry, project, it) },
            )
        }
    }
    composable("gitlab/job/{project}/{id}") { entry ->
        val project = entry.argument("project")
        val id = entry.argument("id").toLong()
        GitLabGate(nav, gitLab, linkPending) { session ->
            JobScreen(
                viewModel = viewModel(key = session.key()) { JobViewModel(gitLab, project, id) },
                id = id,
                onBack = { nav.back(entry) },
                onOpenJob = { nav.navigate("gitlab/job/${Uri.encode(project)}/${it.id}") },
            )
        }
    }
    composable("gitlab/new-mr/{project}?source={source}") { entry ->
        val project = entry.argument("project")
        GitLabGate(nav, gitLab, linkPending) { session ->
            NewMrScreen(
                viewModel = viewModel(key = session.key()) { NewMrViewModel(gitLab, project) },
                initialSource = entry.argument("source"),
                onBack = { nav.back(entry) },
                onCreated = {
                    // «Назад» из созданного MR не должно возвращать к уже отправленной форме.
                    if (nav.currentBackStackEntry == entry) {
                        nav.popBackStack()
                        nav.openMr(project, it.iid)
                    }
                },
            )
        }
    }
    composable("gitlab/mr/{project}/{iid}?tab={tab}") { entry ->
        val project = entry.argument("project")
        val iid = entry.argument("iid").toLong()
        GitLabGate(nav, gitLab, linkPending) { session ->
            MrScreen(
                viewModel = viewModel(key = session.key()) { MrViewModel(gitLab, project, iid) },
                iid = iid,
                initialTab = entry.tab(MrTab.Overview),
                onBack = { nav.back(entry) },
                onOpenCommit = { nav.openCommit(project, it) },
                onOpenPipeline = { nav.openPipeline(entry, project, it) },
                linkedTasks = { url -> MrTasks(app.repository, url) { nav.open("task/${Uri.encode(it)}") } },
            )
        }
    }
    composable("gitlab/commit/{project}/{sha}") { entry ->
        val project = entry.argument("project")
        val sha = entry.argument("sha")
        GitLabGate(nav, gitLab, linkPending) { session ->
            CommitScreen(
                viewModel = viewModel(key = session.key()) { CommitViewModel(gitLab, project, sha) },
                title = sha.take(8),
                onBack = { nav.back(entry) },
                onOpenPipeline = { nav.openPipeline(entry, project, it) },
            )
        }
    }
}

/** Без действующего токена вместо любого экрана GitLab показывается подключение. */
@Composable
private fun GitLabGate(
    nav: NavController,
    gitLab: GitLabRepository,
    linkPending: Boolean,
    content: @Composable (Session) -> Unit,
) {
    val session by gitLab.session.collectAsStateWithLifecycle()
    val current = session
    if (current != null) {
        content(current)
    } else {
        // Отдельная модель на каждое отключение, чтобы показать его причину.
        val key = remember { UUID.randomUUID().toString() }
        GitLabConnectScreen(viewModel(key = key) { ConnectViewModel(gitLab) }, linkPending) { BottomBar(nav, GITLAB) }
    }
}

/** Вход в Harness не нужен для GitLab, поэтому закрывает только экраны задач. */
@Composable
private fun HarnessGate(nav: NavController, repository: Repository, content: @Composable (Session) -> Unit) {
    val session by repository.session.collectAsStateWithLifecycle()
    val current = session
    if (current != null) {
        content(current)
    } else {
        val key = remember { UUID.randomUUID().toString() }
        LoginScreen(viewModel(key = key) { LoginViewModel(repository) }) { BottomBar(nav, TASKS) }
    }
}

@Composable
private fun BottomBar(nav: NavController, current: String) {
    val app = LocalContext.current.applicationContext as App
    val events by app.events.state.collectAsStateWithLifecycle()
    NavigationBar {
        listOf(
            Triple(TASKS, "Задачи", Icons.AutoMirrored.Filled.List),
            Triple(GITLAB, "GitLab", Icons.Default.Share),
            Triple(EVENTS, "События", Icons.Default.Notifications),
        ).forEach { (route, label, icon) ->
            NavigationBarItem(
                selected = route == current,
                onClick = { nav.switchTab(route) },
                icon = {
                    BadgedBox(badge = { if (route == EVENTS && events.unread > 0) Badge { Text("${events.unread}") } }) {
                        Icon(icon, contentDescription = null)
                    }
                },
                label = { Text(label) },
            )
        }
    }
}

/** Данные экранов не должны переходить к другому аккаунту. */
private fun Session.key() = "${hashCode()}"

private fun NavBackStackEntry.argument(name: String) = arguments?.getString(name).orEmpty()

private inline fun <reified T : Enum<T>> NavBackStackEntry.tab(default: T): T =
    enumValues<T>().find { it.name == argument("tab") } ?: default

/** Повторное нажатие во время анимации не должно закрыть ещё и предыдущий экран. */
private fun NavController.back(from: NavBackStackEntry) {
    if (currentBackStackEntry == from) popBackStack()
}

private fun NavController.switchTab(route: String) = navigate(route) {
    popUpTo(TASKS) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

private fun NavController.open(route: String) = navigate(route) { launchSingleTop = true }

private fun NavController.openEvent(event: AppEvent) {
    if (event.task != null) open("task/${Uri.encode(event.task)}")
    if (event.project != null && event.iid != null) openMr(event.project, event.iid)
}

private fun NavController.openMr(project: String, iid: Long) = open("gitlab/mr/${Uri.encode(project)}/$iid")

private fun NavController.openNewMr(project: String, source: String) =
    open("gitlab/new-mr/${Uri.encode(project)}?source=${Uri.encode(source)}")

private fun NavController.openCommit(project: String, commit: GlCommit) =
    open("gitlab/commit/${Uri.encode(project)}/${commit.id}")

private fun NavController.openRef(project: String, name: String) =
    open("gitlab/ref/${Uri.encode(project)}?name=${Uri.encode(name)}")

/**
 * Пайплайн может открываться поверх другого пайплайна, поэтому launchSingleTop здесь не подходит,
 * а от двойного нажатия защищает проверка текущего экрана. У MR из форка пайплайн живёт в другом проекте.
 */
private fun NavController.openPipeline(from: NavBackStackEntry, project: String, pipeline: GlPipeline) {
    if (currentBackStackEntry != from) return
    navigate("gitlab/pipeline/${Uri.encode(pipeline.projectId?.toString() ?: project)}/${pipeline.id}")
}
