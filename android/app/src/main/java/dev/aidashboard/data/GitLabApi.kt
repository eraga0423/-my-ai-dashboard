package dev.aidashboard.data

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class Page<T>(val items: List<T>, val next: Int?)

enum class MrFilter { Review, Assigned, Mine }

/** Проект в запросах — числовой ID или полный путь: GitLab принимает оба варианта. */
class GitLabApi(private val client: OkHttpClient = httpClient) {
    suspend fun user(server: HttpUrl, token: String): GlUser =
        get(Session(server.toString(), "", token), GlUser.serializer(), "user")

    suspend fun mergeRequests(session: Session, filter: MrFilter, page: Int): Page<GlMergeRequest> {
        val scope = when (filter) {
            MrFilter.Review -> arrayOf("scope" to "all", "reviewer_username" to session.username)
            MrFilter.Assigned -> arrayOf("scope" to "assigned_to_me")
            MrFilter.Mine -> arrayOf("scope" to "created_by_me")
        }
        return page(session, GlMergeRequest.serializer(), page, "merge_requests", query = OPENED + scope)
    }

    suspend fun projects(session: Session, page: Int): Page<GlProject> = page(
        session, GlProject.serializer(), page, "projects",
        query = arrayOf(
            "membership" to "true",
            "archived" to "false",
            "simple" to "true",
            "order_by" to "last_activity_at",
        ),
    )

    suspend fun projectMergeRequests(session: Session, project: String, page: Int): Page<GlMergeRequest> =
        page(session, GlMergeRequest.serializer(), page, "projects", project, "merge_requests", query = OPENED)

    /** Без [ref] GitLab возвращает коммиты основной ветки. */
    suspend fun projectCommits(session: Session, project: String, ref: String?, page: Int): Page<GlCommit> = page(
        session, GlCommit.serializer(), page, "projects", project, "repository", "commits",
        query = if (ref == null) emptyArray() else arrayOf("ref_name" to ref),
    )

    /**
     * Находит ветку или тег в начале [path]: в ссылке за именем может идти путь к файлу, а само имя
     * может содержать «/». Ветки `a` и `a/b` в Git не бывают одновременно, поэтому ответ однозначен.
     */
    suspend fun resolveRef(session: Session, project: String, path: String): String {
        val parts = path.split('/')
        for (size in 1..minOf(parts.size, MAX_REF_PARTS)) {
            val ref = parts.take(size).joinToString("/")
            try {
                commit(session, project, ref)
                return ref
            } catch (e: ApiException) {
                if (e.code != 404) throw e
            }
        }
        throw ApiException(404, "Ветка или тег не найдены")
    }

    suspend fun mergeRequest(session: Session, project: String, iid: Long): GlMergeRequest =
        get(session, GlMergeRequest.serializer(), "projects", project, "merge_requests", "$iid")

    suspend fun approvals(session: Session, project: String, iid: Long): GlApprovals =
        get(session, GlApprovals.serializer(), "projects", project, "merge_requests", "$iid", "approvals")

    suspend fun mrCommits(session: Session, project: String, iid: Long, page: Int): Page<GlCommit> =
        page(session, GlCommit.serializer(), page, "projects", project, "merge_requests", "$iid", "commits")

    suspend fun mrDiffs(session: Session, project: String, iid: Long, page: Int): Page<GlDiff> =
        page(session, GlDiff.serializer(), page, "projects", project, "merge_requests", "$iid", "diffs")

    suspend fun commit(session: Session, project: String, sha: String): GlCommit =
        get(session, GlCommit.serializer(), "projects", project, "repository", "commits", sha)

    suspend fun commitDiffs(session: Session, project: String, sha: String, page: Int): Page<GlDiff> =
        page(session, GlDiff.serializer(), page, "projects", project, "repository", "commits", sha, "diff")

    /** GitLab ответит 409, если в MR уже есть коммиты новее [sha]. */
    suspend fun approve(session: Session, project: String, iid: Long, sha: String) {
        val body = HarnessJson.encodeToString(ApproveRequest.serializer(), ApproveRequest(sha))
        post(session, body, "projects", project, "merge_requests", "$iid", "approve")
    }

    suspend fun unapprove(session: Session, project: String, iid: Long) =
        post(session, "{}", "projects", project, "merge_requests", "$iid", "unapprove")

    private suspend fun post(session: Session, body: String, vararg path: String) {
        val request = request(session, path).post(body.toRequestBody(JSON_TYPE)).build()
        client.fetch(request, JsonElement.serializer())
    }

    private suspend fun <T> get(session: Session, type: DeserializationStrategy<T>, vararg path: String): T =
        client.fetch(request(session, path).build(), type).data

    private suspend fun <T> page(
        session: Session,
        type: KSerializer<T>,
        page: Int,
        vararg path: String,
        query: Array<out Pair<String, String>> = emptyArray(),
    ): Page<T> {
        val request = request(session, path, arrayOf(*query, "page" to "$page", "per_page" to "$PER_PAGE"))
        val reply = client.fetch(request.build(), ListSerializer(type))
        return Page(reply.data, reply.headers["x-next-page"]?.toIntOrNull())
    }

    private fun request(
        session: Session,
        path: Array<out String>,
        query: Array<out Pair<String, String>> = emptyArray(),
    ): Request.Builder {
        val url = session.server.toHttpUrl().newBuilder().addPathSegments("api/v4")
        path.forEach(url::addPathSegment)
        query.forEach { (name, value) -> url.addQueryParameter(name, value) }
        // OkHttp убирает Authorization при редиректе на другой хост, в отличие от PRIVATE-TOKEN.
        return Request.Builder().url(url.build()).header("Authorization", "Bearer ${session.token}")
    }

    private companion object {
        const val PER_PAGE = 30
        const val MAX_REF_PARTS = 8
        val OPENED = arrayOf("state" to "opened", "order_by" to "updated_at")
    }
}
