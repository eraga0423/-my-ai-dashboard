package dev.aidashboard.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** MR одинаков, если совпадают сервер, проект и номер. Названия и ветки для связи не используются. */
data class MrKey(val server: String, val project: String, val iid: Long) {
    override fun toString() = "$server/$project!$iid"
}

fun mrKey(url: String?): MrKey? {
    val parsed = url?.toHttpUrlOrNull() ?: return null
    val server = parsed.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
    val target = (parseGitLabLink(url, server) as? LinkResult.Open)?.target as? GitLabTarget.MergeRequest ?: return null
    // GitLab не различает регистр в пути проекта.
    return MrKey(server.trimEnd('/'), target.project.lowercase(), target.iid)
}

/** Задачи, для которых Harness сам записал этот MR. */
fun tasksOf(mrUrl: String?, tasks: List<TaskSummary>): List<TaskSummary> {
    val key = mrKey(mrUrl) ?: return emptyList()
    return tasks.filter { task -> task.mergeRequests.any { mrKey(it.url) == key } }
}

/** MR задачи на подключённом GitLab; у остальных своё состояние не узнать. */
fun MergeRequest.target(server: String): GitLabTarget.MergeRequest? =
    url?.let { (parseGitLabLink(it, server) as? LinkResult.Open)?.target as? GitLabTarget.MergeRequest }
