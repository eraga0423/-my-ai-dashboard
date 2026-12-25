package dev.aidashboard.data

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** [total] известен не для всех списков. */
data class Page<T>(val items: List<T>, val next: Int?, val total: Int? = null)

enum class MrFilter { Review, Assigned, Mine }

/** Проект в запросах — числовой ID или полный путь: GitLab принимает оба варианта. */
class GitLabApi(private val client: OkHttpClient = httpClient) {
    suspend fun user(server: HttpUrl, token: String): GlUser =
        get(Session(server.toString(), "", token), GlUser.serializer(), "user")

    suspend fun mergeRequests(
        session: Session,
        filter: MrFilter,
        page: Int,
        perPage: Int = PER_PAGE,
    ): Page<GlMergeRequest> {
        val scope = when (filter) {
            MrFilter.Review -> arrayOf("scope" to "all", "reviewer_username" to session.username)
            MrFilter.Assigned -> arrayOf("scope" to "assigned_to_me")
            MrFilter.Mine -> arrayOf("scope" to "created_by_me")
        }
        return page(session, GlMergeRequest.serializer(), page, "merge_requests", query = OPENED + scope, perPage = perPage)
    }

    /** Все MR, ждущие ревью пользователя; второе значение — false, если список обрезан. */
    suspend fun reviewQueue(session: Session): Pair<List<GlMergeRequest>, Boolean> =
        all(MAX_REVIEW_PAGES) { mergeRequests(session, MrFilter.Review, it, MAX_PER_PAGE) }

    suspend fun projects(session: Session, page: Int): Page<GlProject> = page(
        session, GlProject.serializer(), page, "projects",
        query = arrayOf(
            "membership" to "true",
            "archived" to "false",
            "simple" to "true",
            "order_by" to "last_activity_at",
        ),
    )

    suspend fun project(session: Session, project: String): GlProject =
        get(session, GlProject.serializer(), "projects", project)

    suspend fun branches(session: Session, project: String, search: String, page: Int): Page<GlBranch> = page(
        session, GlBranch.serializer(), page, "projects", project, "repository", "branches",
        query = arrayOf("sort" to "updated_desc") + searchQuery(search),
    )

    suspend fun tags(session: Session, project: String, search: String, page: Int): Page<GlTag> = page(
        session, GlTag.serializer(), page, "projects", project, "repository", "tags",
        query = arrayOf("order_by" to "updated", "sort" to "desc") + searchQuery(search),
    )

    /** Коммиты, которые есть в [to], но которых нет в [from]. */
    suspend fun commitsBetween(session: Session, project: String, from: String, to: String, page: Int): Page<GlCommit> =
        projectCommits(session, project, "$from..$to", page)

    suspend fun countCommits(session: Session, project: String, from: String, to: String): CommitCount {
        val (commits, complete) = all(MAX_COUNT_PAGES) { page ->
            page(
                session, GlCommit.serializer(), page, "projects", project, "repository", "commits",
                query = arrayOf("ref_name" to "$from..$to"), perPage = MAX_PER_PAGE,
            )
        }
        return CommitCount(commits.size, capped = !complete)
    }

    /** null — у версий нет общей истории. */
    suspend fun mergeBase(session: Session, project: String, a: String, b: String): GlCommit? = try {
        val path = arrayOf("projects", project, "repository", "merge_base")
        val request = request(session, path, arrayOf("refs[]" to a, "refs[]" to b))
        client.fetch(request.build(), GlCommit.serializer().nullable).data
    } catch (e: ApiException) {
        if (e.code == 404) null else throw e
    }

    /** Изменения [to] относительно общего предка с [from], как в MR. GitLab отдаёт их одним ответом. */
    suspend fun compareDiffs(session: Session, project: String, from: String, to: String): Page<GlDiff> {
        val path = arrayOf("projects", project, "repository", "compare")
        val request = request(session, path, arrayOf("from" to from, "to" to to, "straight" to "false"))
        val compare = client.fetch(request.build(), GlCompare.serializer()).data
        if (compare.timeout) throw DataException("GitLab не успел сравнить версии: изменений слишком много")
        return Page(compare.diffs, null)
    }

    suspend fun openMergeRequestsFrom(session: Session, project: String, branch: String): List<GlMergeRequest> = page(
        session, GlMergeRequest.serializer(), 1, "projects", project, "merge_requests",
        query = OPENED + ("source_branch" to branch),
    ).items

    /** Без [ref] и [status] — все пайплайны проекта, новые сначала. */
    suspend fun pipelines(session: Session, project: String, ref: String?, status: String?, page: Int): Page<GlPipeline> =
        page(
            session, GlPipeline.serializer(), page, "projects", project, "pipelines",
            query = listOfNotNull(ref?.let { "ref" to it }, status?.let { "status" to it }).toTypedArray(),
        )

    suspend fun mrPipelines(session: Session, project: String, iid: Long, page: Int): Page<GlPipeline> =
        page(session, GlPipeline.serializer(), page, "projects", project, "merge_requests", "$iid", "pipelines")

    suspend fun pipeline(session: Session, project: String, id: Long): GlPipeline =
        get(session, GlPipeline.serializer(), "projects", project, "pipelines", "$id")

    /** Задачи со всеми попытками; второе значение — false, если список обрезан. */
    suspend fun pipelineJobs(session: Session, project: String, id: Long, triggers: Boolean): Pair<List<GlJob>, Boolean> =
        all(MAX_JOB_PAGES) { page ->
            page(
                session, GlJob.serializer(), page, "projects", project, "pipelines", "$id",
                if (triggers) "bridges" else "jobs",
                query = arrayOf("include_retried" to "true"), perPage = MAX_PER_PAGE,
            )
        }

    suspend fun job(session: Session, project: String, id: Long): GlJob =
        get(session, GlJob.serializer(), "projects", project, "jobs", "$id")

    suspend fun jobLog(session: Session, project: String, id: Long): Tail =
        client.fetchTail(request(session, arrayOf("projects", project, "jobs", "$id", "trace")).build(), MAX_LOG_BYTES)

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

    suspend fun isBranch(session: Session, project: String, name: String): Boolean = try {
        get(session, GlBranch.serializer(), "projects", project, "repository", "branches", name)
        true
    } catch (e: ApiException) {
        if (e.code == 404) false else throw e
    }

    suspend fun discussions(session: Session, project: String, iid: Long, page: Int): Page<GlDiscussion> = page(
        session, GlDiscussion.serializer(), page, "projects", project, "merge_requests", "$iid", "discussions",
        perPage = MAX_PER_PAGE,
    )

    /** GitLab ответит 409, если в MR уже есть коммиты новее [sha]. */
    suspend fun approve(session: Session, project: String, iid: Long, sha: String) =
        send(session, json(ApproveRequest(sha)), "projects", project, "merge_requests", "$iid", "approve")

    suspend fun unapprove(session: Session, project: String, iid: Long) =
        send(session, EMPTY, "projects", project, "merge_requests", "$iid", "unapprove")

    /** Без [position] обсуждение относится ко всему MR. */
    suspend fun startDiscussion(session: Session, project: String, iid: Long, body: String, position: GlPosition?) =
        send(
            session, json(NoteRequest(body, position)),
            "projects", project, "merge_requests", "$iid", "discussions",
        )

    suspend fun reply(session: Session, project: String, iid: Long, discussion: String, body: String) = send(
        session, json(NoteRequest(body)),
        "projects", project, "merge_requests", "$iid", "discussions", discussion, "notes",
    )

    suspend fun resolve(session: Session, project: String, iid: Long, discussion: String, resolved: Boolean) = send(
        session, json(ResolveRequest(resolved)),
        "projects", project, "merge_requests", "$iid", "discussions", discussion, method = "PUT",
    )

    suspend fun createMergeRequest(session: Session, project: String, body: NewMergeRequest): GlMergeRequest =
        send(session, GlMergeRequest.serializer(), json(body), "projects", project, "merge_requests")

    suspend fun updateMergeRequest(session: Session, project: String, iid: Long, body: UpdateMergeRequest) =
        send(session, json(body), "projects", project, "merge_requests", "$iid", method = "PUT")

    /** GitLab сольёт только версию [MergeRequestBody.sha] и только если это разрешают правила проекта. */
    suspend fun merge(session: Session, project: String, iid: Long, body: MergeRequestBody) =
        send(session, json(body), "projects", project, "merge_requests", "$iid", "merge", method = "PUT")

    suspend fun cancelAutoMerge(session: Session, project: String, iid: Long) =
        send(session, EMPTY, "projects", project, "merge_requests", "$iid", "cancel_auto_merge")

    suspend fun runPipeline(session: Session, project: String, ref: String): GlPipeline =
        send(session, GlPipeline.serializer(), json(PipelineRequest(ref)), "projects", project, "pipeline")

    suspend fun retryPipeline(session: Session, project: String, id: Long) =
        send(session, EMPTY, "projects", project, "pipelines", "$id", "retry")

    suspend fun cancelPipeline(session: Session, project: String, id: Long) =
        send(session, EMPTY, "projects", project, "pipelines", "$id", "cancel")

    /** Возвращает задачу после действия: у повтора это новая задача со своим ID. */
    suspend fun jobAction(session: Session, project: String, id: Long, action: CiAction): GlJob {
        val name = when (action) {
            CiAction.Run -> "play"
            CiAction.Retry -> "retry"
            CiAction.Cancel -> "cancel"
        }
        return send(session, GlJob.serializer(), EMPTY, "projects", project, "jobs", "$id", name)
    }

    private inline fun <reified T> json(value: T): String = HarnessJson.encodeToString(serializer<T>(), value)

    private suspend fun send(session: Session, body: String, vararg path: String, method: String = "POST") {
        client.fetchOk(request(session, path).method(method, OneShotBody(body)).build())
    }

    private suspend fun <T> send(
        session: Session,
        type: DeserializationStrategy<T>,
        body: String,
        vararg path: String,
    ): T = client.fetch(request(session, path).post(OneShotBody(body)).build(), type).data

    private suspend fun <T> get(session: Session, type: DeserializationStrategy<T>, vararg path: String): T =
        client.fetch(request(session, path).build(), type).data

    private suspend fun <T> page(
        session: Session,
        type: KSerializer<T>,
        page: Int,
        vararg path: String,
        query: Array<out Pair<String, String>> = emptyArray(),
        perPage: Int = PER_PAGE,
    ): Page<T> {
        val request = request(session, path, arrayOf(*query, "page" to "$page", "per_page" to "$perPage"))
        val reply = client.fetch(request.build(), ListSerializer(type))
        return Page(reply.data, reply.headers["x-next-page"]?.toIntOrNull(), reply.headers["x-total"]?.toIntOrNull())
    }

    /** Загружает не больше [maxPages] страниц; второе значение — true, если это весь список. */
    private suspend fun <T> all(maxPages: Int, load: suspend (Int) -> Page<T>): Pair<List<T>, Boolean> {
        val items = mutableListOf<T>()
        var next: Int? = 1
        repeat(maxPages) {
            val page = load(next ?: return items to true)
            items += page.items
            next = page.next
        }
        return items to (next == null)
    }

    private fun searchQuery(search: String): Array<Pair<String, String>> =
        if (search.isBlank()) emptyArray() else arrayOf("search" to search.trim())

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
        const val EMPTY = "{}"
        const val PER_PAGE = 30
        const val MAX_REF_PARTS = 8
        const val MAX_PER_PAGE = 100
        const val MAX_COUNT_PAGES = 5
        const val MAX_JOB_PAGES = 5
        const val MAX_REVIEW_PAGES = 3
        const val MAX_LOG_BYTES = 2L * 1024 * 1024
        val OPENED = arrayOf("state" to "opened", "order_by" to "updated_at")
    }
}
