package dev.aidashboard

import dev.aidashboard.data.parseServerUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {
    private fun parse(text: String, local: Boolean = false) = parseServerUrl(text, local)?.toString()

    @Test
    fun `adds https and drops path`() {
        assertEquals("https://harness.example.com/", parse(" harness.example.com "))
        assertEquals("https://harness.example.com:8443/", parse("https://harness.example.com:8443/tasks?x=1#y"))
    }

    @Test
    fun `rejects plain http except local debug backend`() {
        assertNull(parse("http://harness.example.com"))
        assertNull(parse("http://harness.example.com", local = true))
        assertNull(parse("http://10.0.2.2:8090"))
        assertEquals("http://10.0.2.2:8090/", parse("http://10.0.2.2:8090", local = true))
    }

    @Test
    fun `rejects garbage and embedded credentials`() {
        assertNull(parse(""))
        assertNull(parse("ftp://example.com"))
        assertNull(parse("https://user:pass@example.com"))
    }
}
