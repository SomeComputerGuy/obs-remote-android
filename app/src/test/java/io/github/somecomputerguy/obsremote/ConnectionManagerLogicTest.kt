package io.github.somecomputerguy.obsremote
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class ConnectionManagerLogicTest {
    @Test fun backoffSequence() {
        assertEquals(listOf(5_000L, 10_000L, 30_000L, 60_000L, 60_000L), (0..4).map(::backoffDelayMs))
    }
    @Test fun notificationText() {
        assertEquals("OBS Remote: 192.168.1.10 - Gameplay", notificationLine("192.168.1.10", "Gameplay", ConnectionState.Connected))
        assertEquals("OBS Remote: 192.168.1.10 - Connecting…", notificationLine("192.168.1.10", null, ConnectionState.Connecting))
        assertEquals("OBS Remote: 192.168.1.10 - Reconnecting…", notificationLine("192.168.1.10", null, ConnectionState.Disconnected))
        assertEquals("OBS Remote: 192.168.1.10 - Reconnecting…", notificationLine("192.168.1.10", null, ConnectionState.Failed("x", false)))
    }
    @Test fun hostExtraction() {
        assertEquals("192.168.1.10", hostOfUrl("ws://192.168.1.10:4455"))
        assertEquals("obs.local", hostOfUrl("wss://obs.local"))
    }
    @Test fun retryStillValidRejectsAbandonedDraft() {
        val draft = ConnectionSettings("ws://b:4455", "pw")
        val saved = ConnectionSettings("ws://a:4455", "pw")
        assertFalse(retryStillValid(1, 2, draft, saved))
        assertFalse(retryStillValid(1, 1, draft, saved))
        assertFalse(retryStillValid(1, 1, draft, null))
        assertFalse(retryStillValid(1, 1, null, null))
        assertTrue(retryStillValid(1, 1, saved, saved))
        assertTrue(retryStillValid(1, 1, draft, draft))
    }
}
