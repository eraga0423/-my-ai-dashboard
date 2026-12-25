package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.HarnessApi
import dev.aidashboard.data.optionLines
import dev.aidashboard.data.toApprovalText
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HarnessApiTest {
    private val server = MockWebServer().apply { start() }
    private val api = HarnessApi()

    @After
    fun tearDown() = server.shutdown()

    private fun reply(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test
    fun `login posts credentials without authorization header`() = runBlocking {
        reply("""{"access_token":"t1","token_type":"bearer","expires_in":60,"username":"admin"}""")
        val result = api.login(server.url("/"), "admin", "p\"w")
        assertEquals("t1", result.accessToken)
        val request = server.takeRequest()
        assertEquals("/api/v1/auth/login", request.path)
        assertEquals("""{"username":"admin","password":"p\"w"}""", request.body.readUtf8())
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun `task list tolerates nulls and unknown fields`() = runBlocking {
        reply(
            """{"tasks":[{"id":"a","title":null,"status":"QUEUED","iteration":0,"merge_requests":null,
               "tests_summary":null,"latest_summary":null,"new_field":{"x":1}}],
               "execution_lock_held":false,"scheduler":{"timer_active":null,"interval_seconds":60}}""",
        )
        val task = api.tasks(server.url("/"), "secret").tasks.single()
        assertEquals("a", task.id)
        assertTrue(task.mergeRequests.isEmpty())
        assertEquals("Bearer secret", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `task detail reads both shapes of options and approvals`() = runBlocking {
        reply(
            """{"id":"a","status":"WAITING_FOR_ANSWERS","questions":[
               {"id":"q1","question":"?","options":["да","нет"],"answered":false},
               {"id":"q2","question":"?","options":{"A":"первый"},"answered":true,"answer_data":{"answer":"A","answered_at":"x"}},
               {"id":"q3","question":"?"}],
               "approval_requests":["нужен доступ",{"action":"запуск","reason":"тест","command":"make","n":1}]}""",
        )
        val task = api.task(server.url("/"), "t", "a")
        assertEquals("/api/v1/tasks/a", server.takeRequest().path)
        assertEquals(listOf("да", "нет"), task.questions[0].optionLines())
        assertEquals(listOf("A: первый"), task.questions[1].optionLines())
        assertTrue(task.questions[2].optionLines().isEmpty())
        assertEquals("нужен доступ", task.approvalRequests[0].toApprovalText().title)
        val approval = task.approvalRequests[1].toApprovalText()
        assertEquals(Triple("запуск", "тест", "make"), Triple(approval.title, approval.details, approval.command))
    }

    @Test
    fun `errors expose code and detail`() {
        reply("""{"detail":"Authentication required"}""", 401)
        val e = assertThrows(ApiException::class.java) { runBlocking { api.tasks(server.url("/"), "t") } }
        assertEquals(401, e.code)
        assertEquals("Authentication required", e.message)
    }

    @Test
    fun `non json answers become io errors`() {
        reply("<html>gateway</html>", 502)
        val e = assertThrows(ApiException::class.java) { runBlocking { api.tasks(server.url("/"), "t") } }
        assertEquals("HTTP 502", e.message)
        reply("<html>ok</html>")
        assertThrows(IOException::class.java) { runBlocking { api.tasks(server.url("/"), "t") } }
    }
}
