package com.zidarc.myfileshare

import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Connection
import com.zidarc.myfileshare.core.Item
import com.zidarc.myfileshare.core.State
import java.util.Locale
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordsTest {
    private fun item(sent: Boolean = true, name: String = "a.jpg", size: Long = 2_000_000, state: State = State.DONE, batch: UUID? = null, moved: Long = 0, why: String? = null, text: String? = null) =
        Item(UUID.randomUUID(), sent, text, name, size, batch = batch, count = if (batch == null) null else 3, state = state, moved = moved, why = why)
    private fun computer(link: Connection = Connection.WIFI, metered: Boolean = false, vararg items: Item) = Computer("id", "DESK", "windows", link, false, metered, items.toList())

    @BeforeTest fun english() = Locale.setDefault(Locale.US)

    @Test fun `files sent together are one row, and what is still to do decides its state`() {
        val batch = UUID.randomUUID()
        val rows = rows(listOf(item(batch = batch, state = State.MOVING, moved = 500_000), item(name = "alone.pdf"), item(batch = batch, moved = 2_000_000), item(batch = batch, state = State.FAILED)))
        assertEquals(listOf("3 files", "alone.pdf"), rows.map { it.title })
        assertEquals(State.MOVING, rows[0].state)
        assertEquals("2.5 MB of 6 MB, 1 of 3 sent", detail(rows[0], computer()))
        assertEquals("Sending 3 files, 41%", activity(computer(items = arrayOf(*rows[0].items.toTypedArray()))))
        assertNull(activity(computer(items = arrayOf(item()))))
    }

    @Test fun `waiting says what for`() {
        val big = rows(listOf(item(size = 90_000_000, state = State.WAITING))).single()
        assertTrue(big.waitsForWifi(metered = true))
        assertFalse(big.waitsForWifi(metered = false))
        assertEquals("90 MB, waiting for Wi-Fi to save your mobile data", detail(big, computer(Connection.INTERNET, metered = true)))
        assertEquals("Waiting for DESK", detail(big, computer(Connection.AWAY)))
        assertEquals("Next", detail(big, computer()))
        val coming = rows(listOf(item(sent = false, size = 90_000_000, state = State.WAITING, moved = 1_000_000))).single()
        assertEquals("90 MB, waiting for Wi-Fi to save your mobile data", detail(coming, computer(Connection.INTERNET, metered = true)))
        assertEquals("Paused. Continues when DESK is back.", detail(coming, computer(Connection.AWAY)))
    }

    @Test fun `sizes, links and problems`() {
        assertEquals(listOf("0 bytes", "999 bytes", "1 KB", "1.5 MB", "10 MB", "1 GB"), listOf<Long>(0, 999, 1000, 1_500_000, 9_960_000, 999_900_000).map(::size))
        assertTrue(isLink(" https://example.com/a?b=c\n"))
        assertFalse(isLink("see https://example.com"))
        assertEquals("Not enough space on DESK. Free some up, then try again.", detail(rows(listOf(item(state = State.FAILED, why = "no space"))).single(), computer()))
        assertTrue(detail(rows(listOf(item(sent = false))).single(), computer()).startsWith("2 MB, from DESK, "))
        assertTrue(detail(rows(listOf(item(sent = false, text = "hi", size = 0))).single(), computer()).startsWith("From DESK, "))
    }
}
