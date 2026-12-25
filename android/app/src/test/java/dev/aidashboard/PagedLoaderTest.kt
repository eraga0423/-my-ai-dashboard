package dev.aidashboard

import dev.aidashboard.data.ApiException
import dev.aidashboard.data.Page
import dev.aidashboard.ui.PagedLoader
import dev.aidashboard.ui.approvalError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PagedLoaderTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun `pages are joined without duplicates`() {
        val loader = PagedLoader<Int>(scope, { it }) { page ->
            if (page == 1) Page(listOf(1, 2), 2) else Page(listOf(2, 3), null)
        }
        loader.start()
        loader.more()
        assertEquals(listOf(1, 2, 3), loader.state.value.items)
        assertNull(loader.state.value.next)
    }

    @Test
    fun `failed next page keeps items and can be repeated`() {
        var fail = true
        val loader = PagedLoader<Int>(scope, { it }) { page ->
            if (page == 2 && fail) throw ApiException(500, "x")
            Page(listOf(page), if (page == 1) 2 else null)
        }
        loader.start()
        loader.more()
        assertEquals(listOf(1), loader.state.value.items)
        assertNotNull(loader.state.value.error)
        fail = false
        loader.more()
        assertEquals(listOf(1, 2), loader.state.value.items)
        assertNull(loader.state.value.error)
    }

    @Test
    fun `refresh replaces a running request`() {
        val slow = CompletableDeferred<Page<Int>>()
        var calls = 0
        val loader = PagedLoader<Int>(scope, { it }) { if (calls++ == 0) slow.await() else Page(listOf(9), null) }
        loader.start()
        assertTrue(loader.state.value.loading)
        loader.refresh()
        slow.complete(Page(listOf(1), null))
        assertEquals(listOf(9), loader.state.value.items)
        assertFalse(loader.state.value.loading)
    }

    @Test
    fun `stale approval asks to review again`() {
        assertTrue(approvalError(ApiException(409, "SHA")).contains("новые коммиты"))
    }
}
