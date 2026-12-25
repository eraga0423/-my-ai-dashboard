package dev.aidashboard

import dev.aidashboard.ui.TaskGroup
import dev.aidashboard.ui.formatDate
import dev.aidashboard.ui.statusMeta
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class FormatTest {
    @Test
    fun `dates are shown in local zone`() {
        val zone = ZoneId.of("Asia/Almaty")
        assertEquals("25.12 04:30", formatDate("2026-12-24T23:30:00+00:00", zone, 2026))
        assertEquals("25.12 04:30", formatDate("2026-12-24T23:30:00.123456Z", zone, 2026))
        assertEquals("25.12.2026 04:30", formatDate("2026-12-24T23:30:00Z", zone, 2027))
        assertEquals("—", formatDate(null, zone))
        assertEquals("скоро", formatDate("скоро", zone))
    }

    @Test
    fun `unknown status keeps its name`() {
        assertEquals("NEW_STATE", statusMeta("NEW_STATE").label)
        assertEquals(TaskGroup.Attention, statusMeta("WAITING_FOR_ANSWERS").group)
    }
}
