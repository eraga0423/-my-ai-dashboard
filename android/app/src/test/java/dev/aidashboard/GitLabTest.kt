package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.FileStatus
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GlDiff
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.MrFilter
import dev.aidashboard.data.Session
import dev.aidashboard.data.foldContext
import dev.aidashboard.data.parseDiff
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
        assertEquals(listOf(null, 3, 4, null, 5, null), lines.map { it.old })
        assertEquals(listOf(null, 3, null, 4, 5, null), lines.map { it.new })
        assertEquals("-old", lines[2].text)
        assertTrue(parseDiff("").isEmpty())
    }

    @Test
    fun `file without text diff explains why`() {
        val file = GlDiff(oldPath = "a", newPath = "b", renamedFile = true).toFileDiff()
        assertEquals(FileStatus.Renamed, file.status)
        assertEquals("a" to "b", file.oldPath to file.path)
        assertEquals("Файл переименован, содержимое не изменилось", file.unavailable)
        assertTrue(file.lines.isEmpty())
    }

    @Test
    fun `binary and oversized files are not shown as unchanged`() {
        val binary = GlDiff(newPath = "a.png", diff = "Binary files a/a.png and b/a.png differ\n").toFileDiff()
        assertEquals("Двоичный файл: построчных изменений нет", binary.unavailable)
        assertTrue(binary.lines.isEmpty())
        val large = GlDiff(newPath = "a.lock", tooLarge = true).toFileDiff()
        assertEquals("Изменения слишком большие, GitLab их не отдал", large.unavailable)
    }

    @Test
    fun `folding keeps changes and counts hidden lines`() {
        val folded = foldContext(parseDiff("@@ -1,4 +1,4 @@\n a\n b\n-c\n+d\n e\n"))
        assertEquals(
            listOf("@@ -1,4 +1,4 @@", "⋯ без изменений: 2", "c", "d", "⋯ без изменений: 1"),
            folded.map { it.text },
        )
    }

    @Test
    fun `branch name is separated from the file path`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"id":"abc"}"""))
        assertEquals("feature/x", api.resolveRef(session, "g/a", "feature/x/src/Main.kt"))
        server.takeRequest()
        val path = server.takeRequest().requestUrl!!.encodedPath
        assertEquals("/api/v4/projects/g%2Fa/repository/commits/feature%2Fx", path)
    }

    @Test
    fun `ref lookup stops on errors other than not found`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.resolveRef(session, "g/a", "x/y") } }
        assertEquals(403, e.code)
        assertEquals(1, server.requestCount)
    }
}
