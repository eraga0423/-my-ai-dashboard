package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.CiAction
import dev.aidashboard.data.DiffLine
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GlDiff
import dev.aidashboard.data.GlDiffRefs
import dev.aidashboard.data.GlDiscussion
import dev.aidashboard.data.GlJob
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlMrUser
import dev.aidashboard.data.GlNote
import dev.aidashboard.data.LineKey
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.MergeRequestBody
import dev.aidashboard.data.NewMergeRequest
import dev.aidashboard.data.Session
import dev.aidashboard.data.UpdateMergeRequest
import dev.aidashboard.data.commentPosition
import dev.aidashboard.data.jobActions
import dev.aidashboard.data.lineThreads
import dev.aidashboard.data.pipelineActions
import dev.aidashboard.data.pipelineStages
import dev.aidashboard.data.toFileDiff
import dev.aidashboard.ui.WriteAction
import dev.aidashboard.ui.mergeBlock
import dev.aidashboard.ui.titleFromBranch
import dev.aidashboard.ui.withoutDraft
import dev.aidashboard.ui.writeError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class WriteTest {
    private val server = MockWebServer().apply { start() }
    private val api = GitLabApi()
    private val session = Session(server.url("/").toString(), "me", "tok")
    private val refs = GlDiffRefs("b", "s", "h")
    private val file = GlDiff("old.kt", "new.kt", "@@ -1,2 +1,2 @@\n same\n-was\n+now\n", renamedFile = true).toFileDiff()

    @After
    fun tearDown() = server.shutdown()

    private fun line(kind: LineKind): DiffLine = file.lines.first { it.kind == kind }

    private fun reply(body: String = "{}", code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    /** Метод, путь и тело последнего запроса. */
    private fun sent() = server.takeRequest().run { Triple(method, path!!.removePrefix("/api/v4/projects/5/"), body.readUtf8()) }

    @Test
    fun `merge is bound to the confirmed sha`() = runBlocking {
        repeat(2) { reply() }
        api.merge(session, "5", 7, MergeRequestBody("abc", squash = true, removeSourceBranch = false, null, null))
        val now = """{"sha":"abc","squash":true,"should_remove_source_branch":false}"""
        assertEquals(Triple("PUT", "merge_requests/7/merge", now), sent())
        api.merge(session, "5", 7, MergeRequestBody("abc", squash = false, removeSourceBranch = true, true, true))
        val (_, _, later) = sent()
        assertTrue(later, """"auto_merge":true,"merge_when_pipeline_succeeds":true""" in later)
    }

    @Test
    fun `line comment carries the exact version and side`() = runBlocking {
        reply(code = 201)
        api.startDiscussion(session, "5", 7, "why?", commentPosition(refs, file, line(LineKind.Added)))
        val (method, path, body) = sent()
        assertEquals("POST merge_requests/7/discussions", "$method $path")
        assertEquals(
            """{"body":"why?","position":{"base_sha":"b","start_sha":"s","head_sha":"h","position_type":"text",""" +
                """"old_path":"old.kt","new_path":"new.kt","new_line":2}}""",
            body,
        )
        val removed = commentPosition(refs, file, line(LineKind.Removed))!!
        assertEquals(listOf(2, null), listOf(removed.oldLine, removed.newLine))
        val same = commentPosition(refs, file, line(LineKind.Context))!!
        assertEquals(listOf(1, 1), listOf(same.oldLine, same.newLine))
        assertNull(commentPosition(refs, file, line(LineKind.Hunk)))
        assertNull(commentPosition(GlDiffRefs(), file, line(LineKind.Added)))
    }

    @Test
    fun `replies, resolving and MR changes use their own endpoints`() = runBlocking {
        repeat(6) { reply() }
        api.reply(session, "5", 7, "d1", "ok")
        assertEquals(Triple("POST", "merge_requests/7/discussions/d1/notes", """{"body":"ok"}"""), sent())
        api.resolve(session, "5", 7, "d1", true)
        assertEquals(Triple("PUT", "merge_requests/7/discussions/d1", """{"resolved":true}"""), sent())
        api.updateMergeRequest(session, "5", 7, UpdateMergeRequest(stateEvent = "close"))
        assertEquals(Triple("PUT", "merge_requests/7", """{"state_event":"close"}"""), sent())
        api.cancelAutoMerge(session, "5", 7)
        assertEquals("merge_requests/7/cancel_auto_merge", sent().second)
        api.retryPipeline(session, "5", 9)
        assertEquals("pipelines/9/retry", sent().second)
        api.cancelPipeline(session, "5", 9)
        assertEquals("pipelines/9/cancel", sent().second)
    }

    @Test
    fun `retry returns the new job and creation returns the new MR`() = runBlocking {
        reply("""{"id":12,"status":"pending"}""", 201)
        assertEquals(12L, api.jobAction(session, "5", 11, CiAction.Retry).id)
        assertEquals("jobs/11/retry", sent().second)
        reply("""{"id":1,"iid":8,"project_id":5}""", 201)
        assertEquals(8L, api.createMergeRequest(session, "5", NewMergeRequest("a", "main", "T", "", false)).iid)
        assertEquals("merge_requests", sent().second)
    }

    @Test
    fun `gitlab error lists are readable`() {
        reply("""{"message":["Another open merge request already exists: !5"]}""", 409)
        val list = assertThrows(ApiException::class.java) { runBlocking { api.reply(session, "5", 7, "d", "x") } }
        assertEquals("Another open merge request already exists: !5", list.message)
        reply("""{"message":{"title":["can't be blank"]}}""", 400)
        val fields = assertThrows(ApiException::class.java) { runBlocking { api.reply(session, "5", 7, "d", "x") } }
        assertEquals("title: can't be blank", fields.message)
    }

    @Test
    fun `write is never repeated after a broken connection`() {
        // Первый запрос открывает соединение, на втором сервер принимает данные и обрывает связь.
        reply()
        runBlocking { api.reply(session, "5", 7, "d", "first") }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        reply()
        val e = assertThrows(IOException::class.java) { runBlocking { api.reply(session, "5", 7, "d", "second") } }
        assertEquals(2, server.requestCount)
        assertTrue(writeError(e).contains("могло выполниться"))
    }

    @Test
    fun `unknown result differs from a request that was not sent`() {
        assertTrue(writeError(SocketTimeoutException()).contains("могло выполниться"))
        assertTrue(writeError(ApiException(502, "x")).contains("могло выполниться"))
        assertFalse(writeError(UnknownHostException()).contains("могло выполниться"))
        assertFalse(writeError(ApiException(403, "x")).contains("могло выполниться"))
    }

    @Test
    fun `confirmed action finishes after the screen is closed and runs once`() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        var finished = false
        val action = WriteAction(scope)
        repeat(2) {
            action.run {
                runs++
                gate.await()
                finished = true
            }
        }
        scope.cancel()
        gate.complete(Unit)
        assertEquals(1, runs)
        assertTrue(finished)
    }

    @Test
    fun `merge is offered only when gitlab allows it`() {
        val mr = GlMergeRequest(1, 7, 5, state = "opened", sha = "a", mergeStatus = "mergeable", user = GlMrUser(true))
        assertNull(mergeBlock(mr))
        assertNull(mergeBlock(mr.copy(mergeStatus = "ci_still_running")))
        val blocked = listOf(
            mr.copy(state = "merged"), mr.copy(user = GlMrUser(false)), mr.copy(user = null), mr.copy(sha = null),
            mr.copy(mergeStatus = null), mr.copy(mergeStatus = "conflict"), mr.copy(mergeStatus = "checking"),
            mr.copy(mergeStatus = "new_unknown_status"),
        )
        blocked.forEach { assertTrue("$it", mergeBlock(it) != null) }
    }

    @Test
    fun `titles are prepared for drafts and branches`() {
        assertEquals("Fix", withoutDraft("Draft: [Draft] Fix"))
        assertEquals("Drafting board", withoutDraft("Drafting board"))
        assertEquals("Add login page", titleFromBranch("feature/add-login_page"))
    }

    @Test
    fun `ci actions follow the status`() {
        assertEquals(listOf(CiAction.Run), jobActions("manual"))
        assertEquals(listOf(CiAction.Cancel), jobActions("running"))
        assertEquals(listOf(CiAction.Retry), jobActions("failed"))
        assertTrue(jobActions("skipped").isEmpty())
        val stages = pipelineStages(listOf(GlJob(1, "t", "test", "failed"), GlJob(2, "d", "test", "running")), emptyList())
        assertEquals(listOf(CiAction.Retry, CiAction.Cancel), pipelineActions("running", stages))
        assertTrue(pipelineActions("success", emptyList()).isEmpty())
    }

    @Test
    fun `threads stay under their lines only for the shown version`() {
        fun thread(id: String, resolved: Boolean, refs: GlDiffRefs) = GlDiscussion(
            id,
            listOf(
                GlNote(1, resolvable = true, resolved = resolved, position = commentPosition(refs, file, line(LineKind.Added))),
                GlNote(2, resolvable = true, resolved = true),
            ),
        )
        val threads = listOf(thread("a", true, refs), thread("b", false, refs), thread("old", false, refs.copy(head = "x")))
        assertEquals(listOf(true, false, false), threads.map { it.resolved })
        val byLine = lineThreads(threads + GlDiscussion("plain", listOf(GlNote(3))), refs)
        assertEquals(mapOf(LineKey("new.kt", null, 2) to listOf("a", "b")), byLine.mapValues { (_, list) -> list.map { it.id } })
    }
}
