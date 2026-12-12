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
        assertEquals("192.168.1.10:8080", hostOfUrl("ws://192.168.1.10:8080"))
        assertEquals("obs.local", hostOfUrl("wss://obs.local"))
        assertEquals("obs.local", hostOfUrl("wss://obs.local:443"))
        assertEquals("obs.example.com", hostOfUrl("ws://obs.example.com:4455/path?token=abc#frag"))
        assertEquals("[fd00::1]", hostOfUrl("ws://[fd00::1]:4455"))
        assertEquals("[fd00::1]:8080", hostOfUrl("ws://[fd00::1]:8080"))
    }
    @Test fun hostExtractionNeverLeaksUserinfoOrRawInput() {
        val shown = hostOfUrl("ws://user:secret@obs.example.com:8080")
        assertEquals("obs.example.com:8080", shown); assertFalse(shown.contains("secret")); assertFalse(shown.contains("user"))
        assertEquals("unknown host", hostOfUrl("ws://:4455")); assertEquals("unknown host", hostOfUrl("plain"))
        assertEquals("unknown host", hostOfUrl("//obs.example.com:4455"))
        assertEquals("unknown host", hostOfUrl("ws://exa mple.com")); assertEquals("unknown host", hostOfUrl(""))
    }
    @Test fun draftValidatedNeedsConnectedAndLoaded() {
        assertTrue(draftValidated(ConnectionState.Connected, true))
        assertFalse(draftValidated(ConnectionState.Connected, false))
        assertFalse(draftValidated(ConnectionState.Connecting, true))
        assertFalse(draftValidated(ConnectionState.Failed("x", false), true))
        assertFalse(draftValidated(ConnectionState.Disconnected, true))
    }
    @Test fun authFailureAppliesOnlyWhileStillCurrent() {
        val auth = ConnectionState.Failed("Wrong password", true)
        assertTrue(authFailureApplies(auth, auth))
        assertFalse(authFailureApplies(auth, ConnectionState.Connecting))
        assertFalse(authFailureApplies(auth, ConnectionState.Connected))
        assertFalse(authFailureApplies(ConnectionState.Failed("x", false), ConnectionState.Failed("x", false)))
        assertFalse(authFailureApplies(ConnectionState.Disconnected, ConnectionState.Disconnected))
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
    @Test fun promotionClaimableOnlyWhenDraftAndPreviousIntact() {
        val settings = ConnectionSettings("ws://a:4455", "pw")
        val other = ConnectionSettings("ws://b:4455", "pw")
        val previous = ConnectionSettings("ws://old:4455", "pw")
        assertTrue(promotionClaimable(settings, previous, settings, previous))
        assertTrue(promotionClaimable(settings, null, settings, null))
        assertFalse(promotionClaimable(null, previous, settings, previous))
        assertFalse(promotionClaimable(other, previous, settings, previous))
        assertFalse(promotionClaimable(settings, other, settings, previous))
        assertFalse(promotionClaimable(settings, settings, settings, previous))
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
    @Test fun draftValidatedForSocketNeedsMatchingSocket() { assertTrue(draftValidatedForSocket(ConnectionState.Connected, true, 7, 7)); assertFalse(draftValidatedForSocket(ConnectionState.Connected, true, 6, 7)); assertFalse(draftValidatedForSocket(ConnectionState.Connected, true, 7, -1)); assertFalse(draftValidatedForSocket(ConnectionState.Connected, false, 7, 7)); assertFalse(draftValidatedForSocket(ConnectionState.Connecting, true, 7, 7)) }
    @Test fun notificationDenialSnackbarOnlyWhenDialogShown() { assertTrue(notificationDenialSnackbar(false, true, true)); assertTrue(notificationDenialSnackbar(false, false, true)); assertTrue(notificationDenialSnackbar(true, false, false)); assertTrue(notificationDenialSnackbar(true, true, false)); assertFalse(notificationDenialSnackbar(false, false, false)) }
    @Test fun notificationEpisodeIsNewOnlyOnFirstOrGenuineStop() { assertTrue(notificationEpisodeIsNew(false, false)); assertTrue(notificationEpisodeIsNew(false, true)); assertTrue(notificationEpisodeIsNew(true, true)); assertFalse(notificationEpisodeIsNew(true, false)) }
    @Test fun serviceStartFailureNotifiesOncePerEpisode() { assertTrue(serviceStartFailureShouldNotify(false)); assertFalse(serviceStartFailureShouldNotify(true)) }
    @Test fun authFailureAppliesToAttemptIgnoredWhileConnectPending() {
        val auth = ConnectionState.Failed("Wrong password", true)
        assertFalse(authFailureAppliesToAttempt(auth, auth, 3, 3))
        assertTrue(authFailureAppliesToAttempt(auth, auth, -1, 3))
        assertTrue(authFailureAppliesToAttempt(auth, auth, 2, 3))
        assertFalse(authFailureAppliesToAttempt(auth, ConnectionState.Connecting, -1, 3))
        assertFalse(authFailureAppliesToAttempt(ConnectionState.Failed("x", false), ConnectionState.Failed("x", false), -1, 3))
    }
    @Test fun authFailureAppliesAtPendingClearOnlyForCurrentGeneration() {
        val auth = ConnectionState.Failed("Wrong password", true)
        assertTrue(authFailureAppliesAtPendingClear(auth, 3, 3))
        assertFalse(authFailureAppliesAtPendingClear(auth, 2, 3))
        assertFalse(authFailureAppliesAtPendingClear(ConnectionState.Connecting, 3, 3))
        assertFalse(authFailureAppliesAtPendingClear(ConnectionState.Failed("x", false), 3, 3))
        assertFalse(authFailureAppliesAtPendingClear(ConnectionState.Disconnected, 3, 3))
    }
    @Test fun promotionStillCurrentNeedsGenerationSocketAndClaim() {
        val settings = ConnectionSettings("ws://a:4455", "pw")
        val previous = ConnectionSettings("ws://old:4455", "pw")
        fun valid(draftGen: Int = 3, gen: Int = 3, draftSocketGen: Int = 3, conn: ConnectionState = ConnectionState.Connected, loaded: Boolean = true, socketId: Int = 7, expectedSocketId: Int = 7, draft: ConnectionSettings? = settings, saved: ConnectionSettings? = previous, prev: ConnectionSettings? = previous) =
            promotionStillCurrent(draftGen, gen, draftSocketGen, conn, loaded, socketId, expectedSocketId, draft, saved, settings, prev)
        assertTrue(valid())
        assertTrue(valid(prev = null, saved = null))
        assertFalse(valid(draftGen = 2))
        assertFalse(valid(gen = 4))
        assertFalse(valid(draftSocketGen = 2))
        assertFalse(valid(conn = ConnectionState.Connecting))
        assertFalse(valid(loaded = false))
        assertFalse(valid(socketId = 6))
        assertFalse(valid(expectedSocketId = -1))
        assertFalse(valid(draft = null))
        assertFalse(valid(draft = previous))
        assertFalse(valid(saved = settings))
    }
    @Test fun sceneOrderWriteValidRejectsForgottenThenReaddedUrl() {
        val url = "ws://a:4455"
        assertTrue(sceneOrderWriteValid(1, 1, 5, 5, url, url))
        assertFalse(sceneOrderWriteValid(1, 2, 5, 5, url, url))
        assertFalse(sceneOrderWriteValid(1, 1, 5, 6, url, url))
        assertFalse(sceneOrderWriteValid(1, 1, 5, 5, url, "ws://b:4455"))
        assertFalse(sceneOrderWriteValid(1, 1, 5, 5, url, null))
    }
    @Test fun deferredAuthFailureAppliesAtEnsureConnectedPendingClear() {
        val auth = ConnectionState.Failed("Wrong password", true)
        assertTrue(authFailureAppliesAtPendingClear(auth, 3, 3))
        assertFalse(authFailureAppliesAtPendingClear(auth, -1, 3))
        assertFalse(authFailureAppliesAtPendingClear(auth, 2, 3))
    }
    @Test fun serviceStartFailureRetriesOnlyWhenCurrentAndForeground() {
        assertTrue(serviceStartFailureShouldRetry(true, false))
        assertFalse(serviceStartFailureShouldRetry(true, true))
        assertFalse(serviceStartFailureShouldRetry(false, false))
        assertFalse(serviceStartFailureShouldRetry(false, true))
    }
    @Test fun forgetClearsCredentialsUntilNewTargetIsSaved() {
        assertTrue(forgetShouldClearCredentials(null))
        assertFalse(forgetShouldClearCredentials(ConnectionSettings("ws://a:4455", "pw")))
    }
}
