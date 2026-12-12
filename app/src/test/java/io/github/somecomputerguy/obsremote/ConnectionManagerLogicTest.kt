package io.github.somecomputerguy.obsremote
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.ui.cantConnectText
import io.github.somecomputerguy.obsremote.ui.mayAutoEnsureOnStart
import io.github.somecomputerguy.obsremote.ui.previewRequestWidth
import io.github.somecomputerguy.obsremote.ui.screenshotSampleSize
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
        assertEquals("OBS Remote: 192.168.1.10 - Connecting…", notificationLine("192.168.1.10", null, ConnectionState.Connected))
    }
    @Test fun notificationSceneTextCapsAndFlattens() {
        assertEquals("Gameplay", notificationSceneText("Gameplay"))
        assertEquals("a b c", notificationSceneText("a\nb\tc"))
        assertEquals("a b", notificationSceneText("a\u0001b"))
        val long = notificationSceneText("x".repeat(200))
        assertTrue(long.length <= 60)
        assertTrue(long.endsWith("…"))
        val line = notificationLine("h", "y".repeat(200), ConnectionState.Connected)
        assertFalse(line.contains("\n"))
        assertTrue(line.length <= "OBS Remote: h - ".length + 60)
    }
    @Test fun hostExtraction() {
        assertEquals("192.168.1.10", hostOfUrl("ws://192.168.1.10:4455"))
        assertEquals("obs.local", hostOfUrl("wss://obs.local"))
        assertEquals(":4455", hostOfUrl("ws://:4455"))
        assertEquals("plain", hostOfUrl("plain"))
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
    @Test fun screenshotSampleSizeDownsamplesToRequestedWidth() {
        assertEquals(1, screenshotSampleSize(640, 360, 640))
        assertEquals(2, screenshotSampleSize(1_920, 1_080, 640))
        assertEquals(4, screenshotSampleSize(4_000, 2_250, 640))
        assertEquals(4, screenshotSampleSize(1_280, 720, 320))
    }
    @Test fun screenshotSampleSizeRejectsAbsurdOrInvalid() {
        assertEquals(0, screenshotSampleSize(0, 720, 640))
        assertEquals(0, screenshotSampleSize(1_280, 0, 640))
        assertEquals(0, screenshotSampleSize(1_280, 720, 0))
        assertEquals(0, screenshotSampleSize(1_280, 720, -5))
        assertEquals(0, screenshotSampleSize(20_000, 720, 640))
        assertEquals(0, screenshotSampleSize(1_280, 20_000, 640))
        assertEquals(0, screenshotSampleSize(16_384, 16_384, 640))
        assertEquals(0, screenshotSampleSize(-1, 720, 640))
    }
    @Test fun previewRequestWidthNeverOnePixelFromZero() {
        assertEquals(640, previewRequestWidth(0, 640))
        assertEquals(640, previewRequestWidth(-3, 640))
        assertEquals(480, previewRequestWidth(480, 640))
        assertEquals(960, previewRequestWidth(2_000, 640))
        assertEquals(1, previewRequestWidth(1, 640))
    }
    @Test fun savedCredentialsFailedCoversDraftEqualSaved() {
        val saved = ConnectionSettings("ws://a:4455", "pw")
        val other = ConnectionSettings("ws://b:4455", "pw")
        val auth = ConnectionState.Failed("Wrong password", true)
        assertTrue(savedCredentialsFailed(auth, null, saved))
        assertTrue(savedCredentialsFailed(auth, saved, saved))
        assertFalse(savedCredentialsFailed(auth, other, saved))
        assertFalse(savedCredentialsFailed(auth, null, null))
        assertFalse(savedCredentialsFailed(ConnectionState.Failed("x", false), null, saved))
        assertFalse(savedCredentialsFailed(ConnectionState.Connected, null, saved))
        assertFalse(savedCredentialsFailed(ConnectionState.Disconnected, saved, saved))
    }
    @Test fun cantConnectTextHasSinglePrefix() {
        assertEquals("Can't connect to h:4455: refused", cantConnectText("Can't connect to h:4455: refused"))
        assertEquals("Can't connect: Couldn't load the scene list: boom", cantConnectText("Couldn't load the scene list: boom"))
        assertEquals("Can't connect: Not connected", cantConnectText("Not connected"))
    }
    @Test fun mayAutoEnsureOnStartOnlyFirstOrAfterStop() {
        assertTrue(mayAutoEnsureOnStart(false, false))
        assertTrue(mayAutoEnsureOnStart(true, true))
        assertTrue(mayAutoEnsureOnStart(false, true))
        assertFalse(mayAutoEnsureOnStart(true, false))
    }
}
