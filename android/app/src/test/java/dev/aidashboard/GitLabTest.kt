package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GlDiff
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.MrFilter
import dev.aidashboard.data.MrRef
import dev.aidashboard.data.Session
import dev.aidashboard.data.parseDiff
import dev.aidashboard.data.parseMrUrl
import dev.aidashboard.data.toFileDiff
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitLabTest {
    private val server = MockWebServer().apply { start() }
    private val api = GitLabApi()
    private val session = Session(server.url("/").toString(), "me", "tok")

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `review list is filtered by user and paged`() = runBlocking {
        server.enqueue(
            MockResponse().setHeader("X-Next-Page", "3")
                .setBody("""[{"id":1,"iid":7,"project_id":5,"title":"T","author":null,"reviewers":null}]"""),
        )
        val page = api.mergeRequests(session, MrFilter.Review, 2)
        assertEquals(3, page.next)
        assertEquals(7L, page.items.single().iid)
        val request = server.takeRequest()
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        val url = request.requestUrl!!
        assertEquals("/api/v4/merge_requests", url.encodedPath)
        assertEquals("me", url.queryParameter("reviewer_username"))
        assertEquals("opened", url.queryParameter("state"))
        assertEquals("2", url.queryParameter("page"))
    }

    @Test
    fun `last page has empty next header and project path is encoded`() = runBlocking {
        server.enqueue(MockResponse().setHeader("X-Next-Page", "").setBody("[]"))
        assertNull(api.mrDiffs(session, "group/sub/app", 7, 1).next)
        val path = server.takeRequest().requestUrl!!.encodedPath
        assertEquals("/api/v4/projects/group%2Fsub%2Fapp/merge_requests/7/diffs", path)
    }

    @Test
    fun `approve is bound to the viewed sha`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        api.approve(session, "5", 7, "abc")
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v4/projects/5/merge_requests/7/approve", request.path)
        assertEquals("""{"sha":"abc"}""", request.body.readUtf8())
    }

    @Test
    fun `stale sha is reported with gitlab message`() {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"message":"SHA does not match HEAD"}"""))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.approve(session, "5", 7, "old") } }
        assertEquals(409, e.code)
        assertEquals("SHA does not match HEAD", e.message)
    }

    @Test
    fun `diff lines keep kinds and numbers`() {
        val lines = parseDiff("@@ -3,3 +3,3 @@ fun a()\n ctx\n--old\n++new\n end\n\\ No newline at end of file\n")
        assertEquals(
            listOf(LineKind.Hunk, LineKind.Context, LineKind.Removed, LineKind.Added, LineKind.Context, LineKind.Note),
            lines.map { it.kind },
        )
        assertEquals(listOf(null, 3, 4, 4, 5, null), lines.map { it.number })
        assertEquals("-old", lines[2].text)
        assertTrue(parseDiff("").isEmpty())
    }

    @Test
    fun `file without text diff explains why`() {
        val file = GlDiff(oldPath = "a", newPath = "b", renamedFile = true).toFileDiff()
        assertEquals("a → b", file.path)
        assertEquals("Файл переименован без изменений", file.lines.single().text)
        assertEquals(0, file.added)
    }

    @Test
    fun `mr links open only for the connected server`() {
        val base = "https://gitlab.com/"
        assertEquals(MrRef("group/sub/app", 185), parseMrUrl("https://gitlab.com/group/sub/app/-/merge_requests/185", base))
        assertEquals(MrRef("g/a", 1), parseMrUrl("https://gitlab.com/g/a/-/merge_requests/1/diffs", base))
        assertNull(parseMrUrl("https://evil.example/g/a/-/merge_requests/1", base))
        assertNull(parseMrUrl("https://gitlab.com/g/a", base))
        assertNull(parseMrUrl(null, base))
    }
}
