package dev.aidashboard.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class MrTab { Overview, Changes, Discussions, Commits, Pipelines }

enum class ProjectTab { MergeRequests, Commits, Branches, Tags, Pipelines }

enum class RefTab { Overview, Commits, Changes, Pipelines }

/** Объект GitLab, у которого есть экран в приложении. */
sealed interface GitLabTarget {
    val project: String

    data class Project(override val project: String, val tab: ProjectTab = ProjectTab.MergeRequests) : GitLabTarget

    data class MergeRequest(override val project: String, val iid: Long, val tab: MrTab = MrTab.Overview) : GitLabTarget

    data class Commit(override val project: String, val sha: String) : GitLabTarget

    /** [path] — имя ветки или тега, за которым в ссылке может идти путь к файлу. */
    data class Ref(override val project: String, val path: String, val tab: RefTab = RefTab.Commits) : GitLabTarget

    /** Изменения [head] относительно общего предка с [base]. */
    data class Compare(override val project: String, val base: String, val head: String) : GitLabTarget

    data class Pipeline(override val project: String, val id: Long) : GitLabTarget

    data class Job(override val project: String, val id: Long) : GitLabTarget
}

sealed interface LinkResult {
    data class Open(val target: GitLabTarget) : LinkResult

    /** Ссылка на подключённый GitLab, но экрана для такого объекта нет. */
    data class NoScreen(val url: String) : LinkResult

    data class OtherServer(val url: String, val host: String) : LinkResult

    data object NotFound : LinkResult
}

private val URL = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
private val SHA = Regex("[0-9a-fA-F]{7,64}")
private const val TRAILING = ".,;:!?)]}'»”…*_"

/** Первые части адреса, которые GitLab использует для своих страниц, а не для групп. */
private val RESERVED = setOf(
    "-", "admin", "api", "assets", "dashboard", "explore", "groups", "help", "import", "login", "oauth",
    "profile", "projects", "public", "search", "users", "v2",
)

/** Находит в тексте ссылку на GitLab [server]; остальные ссылки только опознаются. */
fun parseGitLabLink(text: String, server: String): LinkResult {
    val base = server.toHttpUrlOrNull() ?: return LinkResult.NotFound
    val urls = URL.findAll(text).mapNotNull { it.value.trimEnd { c -> c in TRAILING }.toHttpUrlOrNull() }.toList()
        .ifEmpty { listOfNotNull(bareUrl(text, base)) }
    val url = urls.firstOrNull { it.sameServer(base) }
        ?: return urls.firstOrNull()?.let { LinkResult.OtherServer("$it", it.host) } ?: LinkResult.NotFound
    return parseTarget(url)?.let(LinkResult::Open) ?: LinkResult.NoScreen("$url")
}

/** Адрес без схемы, например скопированный из строки браузера. */
private fun bareUrl(text: String, base: HttpUrl): HttpUrl? {
    val clean = text.trim()
    return if (clean.startsWith("${base.host}/", ignoreCase = true) && clean.none(Char::isWhitespace)) {
        "https://$clean".toHttpUrlOrNull()
    } else {
        null
    }
}

private fun HttpUrl.sameServer(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port && username.isEmpty() && password.isEmpty()

private fun parseTarget(url: HttpUrl): GitLabTarget? {
    val segments = url.pathSegments.dropLastWhile { it.isEmpty() }
    if (segments.any { it.isEmpty() }) return null
    val separator = segments.indexOf("-")
    val path = if (separator < 0) segments else segments.take(separator)
    if (path.size < 2 || path.first() in RESERVED || path.any { '/' in it }) return null
    val project = path.joinToString("/")
    if (separator < 0) return GitLabTarget.Project(project)

    val rest = segments.drop(separator + 2)
    return when (segments.getOrNull(separator + 1)) {
        "merge_requests" -> {
            val iid = rest.firstOrNull()?.toId() ?: return null
            // GitLab открывает отдельный коммит MR на вкладке изменений.
            val sha = url.queryParameter("commit_id")?.takeIf(SHA::matches)
            if (sha != null) return GitLabTarget.Commit(project, sha)
            val tab = when {
                // Такие ссылки приходят в уведомлениях о комментариях.
                url.fragment?.startsWith("note_") == true -> MrTab.Discussions
                rest.getOrNull(1) == "diffs" -> MrTab.Changes
                rest.getOrNull(1) == "commits" -> MrTab.Commits
                rest.getOrNull(1) == "pipelines" -> MrTab.Pipelines
                else -> MrTab.Overview
            }
            GitLabTarget.MergeRequest(project, iid, tab)
        }
        "commit" -> rest.firstOrNull()?.takeIf(SHA::matches)?.let { GitLabTarget.Commit(project, it) }
        "tree", "commits" -> rest.takeIf { it.isNotEmpty() }?.let { GitLabTarget.Ref(project, it.joinToString("/")) }
        "branches" -> GitLabTarget.Project(project, ProjectTab.Branches)
        "tags" -> if (rest.isEmpty()) {
            GitLabTarget.Project(project, ProjectTab.Tags)
        } else {
            GitLabTarget.Ref(project, rest.joinToString("/"))
        }
        "compare" -> compareTarget(project, rest.joinToString("/"), url)
        "pipelines" -> if (rest.isEmpty()) {
            url.queryParameter("ref")?.takeIf { it.isNotBlank() }?.let { GitLabTarget.Ref(project, it, RefTab.Pipelines) }
                ?: GitLabTarget.Project(project, ProjectTab.Pipelines)
        } else {
            rest.first().toId()?.let { GitLabTarget.Pipeline(project, it) }
        }
        "jobs" -> rest.firstOrNull()?.toId()?.let { GitLabTarget.Job(project, it) }
        else -> null
    }
}

/** Сравнение с форком и прямое сравнение через две точки приложение показало бы неверно. */
private fun compareTarget(project: String, path: String, url: HttpUrl): GitLabTarget? {
    val refs = path.split("...")
    val plain = refs.size == 2 && refs.none { it.isBlank() || ".." in it || ':' in it }
    if (!plain || "from_project_id" in url.queryParameterNames || url.queryParameter("straight") == "true") return null
    return GitLabTarget.Compare(project, refs[0], refs[1])
}

private fun String.toId() = toLongOrNull()?.takeIf { it > 0 }
