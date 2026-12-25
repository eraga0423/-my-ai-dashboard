package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.CommitCount
import dev.aidashboard.data.GitLabApi
import dev.aidashboard.data.GlJob
import dev.aidashboard.data.LogColor
import dev.aidashboard.data.LogSpan
import dev.aidashboard.data.Session
import dev.aidashboard.data.isCiActive
import dev.aidashboard.data.parseJobLog
import dev.aidashboard.data.pipelineStages
import dev.aidashboard.data.refTitle
import dev.aidashboard.ui.formatDuration
import dev.aidashboard.ui.isStale
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

private const val ESC = "\u001B"

class CiTest {
    private val server = MockWebServer().apply { start() }
    private val api = GitLabApi()
    private val session = Session(server.url("/").toString(), "me", "tok")

    @After
    fun tearDown() = server.shutdown()

    private fun commits(count: Int, next: String = "") = MockResponse().setHeader("X-Next-Page", next)
        .setBody(List(count) { """{"id":"c$it"}""" }.joinToString(",", "[", "]"))

    @Test
    fun `commits are counted over pages of a revision range`() = runBlocking {
        server.enqueue(commits(100, next = "2"))
        server.enqueue(commits(7))
        assertEquals(CommitCount(107), api.countCommits(session, "g/a", "base", "head"))
        val url = server.takeRequest().requestUrl!!
        assertEquals("base..head", url.queryParameter("ref_name"))
        assertEquals("100", url.queryParameter("per_page"))
        assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("page"))
    }

    @Test
    fun `long divergence is reported as a lower bound`() = runBlocking {
        repeat(5) { server.enqueue(commits(100, next = "${it + 2}")) }
        val count = api.countCommits(session, "g/a", "base", "head")
        assertEquals("500+", "$count")
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `comparison starts from the common ancestor and reports a timeout`() {
        server.enqueue(MockResponse().setBody("""{"commits":[{"id":"x"}],"diffs":[{"new_path":"a","diff":"+x"}]}"""))
        val page = runBlocking { api.compareDiffs(session, "g/a", "b", "h") }
        assertEquals("a", page.items.single().newPath)
        assertNull(page.next)
        assertEquals("false", server.takeRequest().requestUrl!!.queryParameter("straight"))
        server.enqueue(MockResponse().setBody("""{"diffs":[],"compare_timeout":true}"""))
        assertThrows(java.io.IOException::class.java) { runBlocking { api.compareDiffs(session, "g/a", "b", "h") } }
    }

    @Test
    fun `unrelated histories have no merge base`() = runBlocking {
        server.enqueue(MockResponse().setBody("null"))
        assertNull(api.mergeBase(session, "g/a", "a", "b"))
        assertEquals(listOf("a", "b"), server.takeRequest().requestUrl!!.queryParameterValues("refs[]"))
    }

    @Test
    fun `branch list carries flags and total`() = runBlocking {
        server.enqueue(
            MockResponse().setHeader("X-Total", "42")
                .setBody("""[{"name":"dev","protected":true,"merged":false,"default":false,"commit":{"id":"abc"}}]"""),
        )
        val page = api.branches(session, "g/a", " de ", 1)
        assertEquals(42, page.total)
        assertTrue(page.items.single().protected)
        assertEquals("de", server.takeRequest().requestUrl!!.queryParameter("search"))
    }

    @Test
    fun `only the tail of a big log is kept, starting from a whole line`() = runBlocking {
        val line = "строка лога с текстом\n"
        val size = line.toByteArray().size
        val total = 3 * 1024 * 1024 / size
        server.enqueue(MockResponse().setBody(line.repeat(total)))
        val tail = api.jobLog(session, "g/a", 9)
        assertTrue(tail.text.startsWith(line))
        assertTrue(tail.text.endsWith(line))
        assertEquals(total.toLong() * size, tail.skipped + tail.text.toByteArray().size)
        assertTrue(tail.text.toByteArray().size <= 2 * 1024 * 1024)
        assertEquals("/api/v4/projects/g%2Fa/jobs/9/trace", server.takeRequest().path)
    }

    @Test
    fun `closed log is an error, not an empty log`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"403 Forbidden"}"""))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.jobLog(session, "g/a", 9) } }
        assertEquals(403, e.code)
    }

    @Test
    fun `retried jobs keep the stage order and show the last attempt`() {
        val jobs = listOf(
            GlJob(9, "build", "build", "success"),
            GlJob(2, "unit", "test", "failed"),
            GlJob(3, "lint", "test", "success"),
            GlJob(1, "build", "build", "failed"),
        )
        val stages = pipelineStages(jobs, listOf(GlJob(4, "deploy", "deploy", "running")))
        assertEquals(listOf("build", "test", "deploy"), stages.map { it.name })
        val build = stages[0].jobs.single()
        assertEquals(9L to 2, build.job.id to build.attempts)
        assertEquals("success", build.job.status)
        assertTrue(stages[2].jobs.single().trigger)
    }

    @Test
    fun `runner timestamps, sections and continuations are removed`() {
        val log = parseJobLog(
            "2026-12-24T14:27:57.786565Z 00O ${ESC}[0KRunning${ESC}[0;m\n" +
                "2026-12-24T14:27:57.786824Z 00O section_start:1798122477:prepare_executor\r${ESC}[0K\n" +
                "2026-12-24T14:27:57.786827Z 00O+${ESC}[0K${ESC}[36;1mPreparing${ESC}[0;m\n" +
                "2026-12-24T14:27:58.000000Z 01E \n" +
                "2026-12-24T14:27:58.100000Z 00O section_end:1798122787:x\r${ESC}[0K\n",
        )
        assertEquals(listOf("Running", "Preparing", ""), log.lines.map { it.text })
        assertEquals(listOf(LogSpan(0, 9, LogColor.Blue, true)), log.lines[1].spans)
    }

    @Test
    fun `colors last until reset and carriage return keeps the final text`() {
        val log = parseJobLog("a ${ESC}[31mred\nstill${ESC}[0m plain\n10%\r50%\r100%\r\n${ESC}[38;5;1mx${ESC}]0;title\u0007y\tz")
        assertEquals(listOf("a red", "still plain", "100%", "xy    z"), log.lines.map { it.text })
        assertEquals(listOf(LogSpan(2, 5, LogColor.Red, false)), log.lines[0].spans)
        assertEquals(listOf(LogSpan(0, 5, LogColor.Red, false)), log.lines[1].spans)
        assertTrue(log.lines[3].spans.isEmpty())
        // Незаконченный код не должен съедать текст.
        assertEquals(listOf("a[1", "tail"), parseJobLog("${ESC}[?25la${ESC}[1\ntail${ESC}").lines.map { it.text })
        assertTrue(parseJobLog("").lines.isEmpty())
    }

    @Test
    fun `statuses, refs and durations are readable`() {
        assertTrue(listOf("running", "pending", "created", "canceling").all(::isCiActive))
        assertFalse(listOf("success", "failed", "manual", "canceled", "skipped").any(::isCiActive))
        assertEquals("MR !12", refTitle("refs/merge-requests/12/merge"))
        assertEquals("feature/x", refTitle("feature/x"))
        assertEquals(listOf("9 с", "5 мин 11 с", "1 ч 2 мин"), listOf(9.6, 311.0, 3725.0).map(::formatDuration))
        val now = OffsetDateTime.parse("2026-12-25T00:00:00Z")
        assertTrue(isStale("2026-09-20T00:00:00Z", now))
        assertFalse(isStale("2026-10-20T00:00:00Z", now))
        assertFalse(isStale(null, now))
    }
}
