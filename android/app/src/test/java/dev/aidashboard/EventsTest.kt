package dev.aidashboard

import dev.aidashboard.data.AppEvent
import dev.aidashboard.data.EventKind
import dev.aidashboard.data.EventSource
import dev.aidashboard.data.GitLabTarget
import dev.aidashboard.data.GlMergeRequest
import dev.aidashboard.data.GlPipeline
import dev.aidashboard.data.MergeRequest
import dev.aidashboard.data.MrMark
import dev.aidashboard.data.TaskSummary
import dev.aidashboard.data.mark
import dev.aidashboard.data.mrEvents
import dev.aidashboard.data.mrKey
import dev.aidashboard.data.taskEvents
import dev.aidashboard.data.tasksOf
import dev.aidashboard.data.watchedMrs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventsTest {
    private val server = "https://gitlab.com/"
    private fun url(iid: Int, project: String = "demo/app") = "https://gitlab.com/$project/-/merge_requests/$iid"
    private fun task(id: String, status: String = "RUNNING", iteration: Int = 1, questions: Int = 0, vararg mrs: String?) =
        TaskSummary(id, status = status, iteration = iteration, questionsCount = questions, mergeRequests = mrs.map { MergeRequest(url = it) })
    private fun mr(iid: Long, state: String = "opened", pipeline: Pair<Long, String>? = null) = GlMergeRequest(
        id = iid, iid = iid, projectId = 7, state = state, webUrl = url(iid.toInt()),
        pipeline = pipeline?.let { (id, status) -> GlPipeline(id, status = status) },
    )

    @Test
    fun `task and mr are linked only by the exact address`() {
        val tasks = listOf(task("a", mrs = arrayOf(url(5))), task("b", mrs = arrayOf(url(50), null, "not a link")), task("c", mrs = arrayOf(url(5, "other/app"))))
        assertEquals(listOf("a"), tasksOf(url(5, "Demo/App") + "/diffs#note_1", tasks).map { it.id })
        assertTrue(tasksOf(null, tasks).isEmpty())
        assertTrue(tasksOf("https://gitlab.example.com/demo/app/-/merge_requests/5", tasks).isEmpty())
        assertNull(mrKey("https://gitlab.com/demo/app/-/issues/5"))
    }

    private fun events(before: TaskSummary?, after: TaskSummary) =
        taskEvents(before?.let { mapOf(it.id to it.mark()) }.orEmpty(), listOf(after), "now") { it }.map { it.kind }

    @Test
    fun `task events skip ordinary work and repeats`() {
        assertEquals(listOf(EventKind.Done), events(task("a"), task("a", "READY_FOR_REVIEW")))
        assertEquals(listOf(EventKind.Failed), events(task("a"), task("a", "ERROR")))
        assertTrue(events(task("a", "QUEUED"), task("a")).isEmpty())
        assertTrue(events(task("a", "ERROR"), task("a", "ERROR")).isEmpty())
        assertEquals(listOf(EventKind.Done), events(task("a", "COMPLETED", 1), task("a", "COMPLETED", 2)))
        assertEquals(listOf(EventKind.Waiting), events(task("a"), task("a", questions = 1)))
        assertTrue(events(task("a", questions = 2), task("a", questions = 1)).isEmpty())
        assertEquals(listOf(EventKind.Failed), events(null, task("a", "ERROR")))
    }

    @Test
    fun `mr events need a previous state`() {
        fun kinds(old: GlMergeRequest?, new: GlMergeRequest) = mrEvents(old?.mark(), new, "now").map { it.kind }
        assertTrue(kinds(null, mr(5, "merged", 1L to "failed")).isEmpty())
        assertEquals(listOf(EventKind.Merged, EventKind.PipelinePassed), kinds(mr(5, pipeline = 1L to "running"), mr(5, "merged", 1L to "success")))
        assertEquals(listOf(EventKind.PipelineFailed), kinds(mr(5, pipeline = 1L to "failed"), mr(5, pipeline = 2L to "failed")))
        assertTrue(kinds(mr(5, pipeline = 1L to "success"), mr(5, pipeline = 2L to "running")).isEmpty())
        assertTrue(kinds(mr(5, pipeline = 1L to "failed"), mr(5, pipeline = 1L to "failed")).isEmpty())
    }

    @Test
    fun `mrs that left the open list are checked first and merged ones are skipped`() {
        fun mark(iid: Long, state: String) = "${mrKey(url(iid.toInt()))}" to MrMark(7, iid, state)
        val known = mapOf(mark(1, "opened"), mark(2, "merged"), mark(3, "closed"), mark(4, "closed"))
        val watched = watchedMrs(listOf(task("a", mrs = arrayOf(url(2), url(3), url(5)))), listOf(mr(6), mr(5)), server, known)
        assertEquals(listOf(1L, 5L, 6L, 3L), watched.values.map { it.iid })
        assertEquals(GitLabTarget.MergeRequest("7", 1), watched.values.first())
    }

    @Test
    fun `one notification covers all unread events`() {
        fun event(id: String) = AppEvent(id, "now", EventSource.Harness, EventKind.Done, "Задача $id", "Готова")
        assertNull(noticeFor(emptyList()))
        assertEquals(Notice("Задача a", listOf("Готова"), "a"), noticeFor(listOf(event("a"))))
        val many = noticeFor((1..9).map { event("$it") })!!
        assertEquals("Новых событий: 9", many.title)
        assertEquals(6, many.lines.size)
        assertNull(many.event)
    }
}
