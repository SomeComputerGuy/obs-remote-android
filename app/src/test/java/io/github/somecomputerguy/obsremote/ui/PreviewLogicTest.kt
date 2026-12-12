package io.github.somecomputerguy.obsremote.ui

import io.github.somecomputerguy.obsremote.obs.ConnectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewLogicTest {
    private fun sampledPixels(w: Int, h: Int, s: Int): Long = (w / s).toLong() * (h / s)

    @Test fun tallFrameIsSampledDownToPixelCap() {
        // Width-only sampling returned 1 here (~31 MP decode); pixel cap must force sampling.
        val s = screenshotSampleSize(1_919, 16_384, 960)
        assertEquals(4, s)
        assertTrue(sampledPixels(1_919, 16_384, s) <= 4_000_000L)
        assertEquals(2, screenshotSampleSize(1_000, 16_000, 960))
    }

    @Test fun sampledPixelsNeverExceedCapForAcceptedSizes() {
        val dims = listOf(1, 320, 640, 1_919, 4_000, 8_000, 16_384)
        for (w in dims) for (h in dims) for (req in listOf(320, 640, 960)) {
            if (w.toLong() * h > 64_000_000L) continue
            val s = screenshotSampleSize(w, h, req)
            assertTrue("sample 0 for ${w}x$h req=$req", s > 0)
            assertTrue("${w}x$h req=$req sample=$s", sampledPixels(w, h, s) <= 4_000_000L)
        }
    }

    @Test fun widthSamplingUnchangedForNormalFrames() {
        assertEquals(1, screenshotSampleSize(640, 360, 640))
        assertEquals(2, screenshotSampleSize(1_920, 1_080, 640))
        assertEquals(4, screenshotSampleSize(4_000, 2_250, 640))
        assertEquals(8, screenshotSampleSize(8_000, 8_000, 960))
    }

    @Test fun absurdSizesRejectedBeforeDecode() {
        assertEquals(0, screenshotSampleSize(1_919, 16_385, 960))
        assertEquals(0, screenshotSampleSize(16_385, 1_919, 960))
        assertEquals(0, screenshotSampleSize(16_384, 16_384, 960))
        assertEquals(0, screenshotSampleSize(8_000, 8_001, 960))
    }

    @Test fun cleanServerTextCapsLikeClientClean() {
        assertEquals("a b", cleanServerText("  a\n \t b  "))
        assertEquals("", cleanServerText(" \n "))
        assertEquals("x".repeat(200), cleanServerText("x".repeat(500)))
        assertEquals("short", cleanServerText("short"))
        assertEquals("a b", cleanServerText("a‮\u0001b"))
    }

    @Test fun passwordAuthErrorsAreExactLiterals() {
        assertTrue(isPasswordAuthError("Wrong password"))
        assertTrue(isPasswordAuthError("Password required"))
        assertTrue(!isPasswordAuthError("wrong password"))
    }

    @Test fun seedPasswordSuppressedOnlyOnAuthFailure() {
        assertEquals("", seedPassword(ConnectionState.Failed("Wrong password", true), "old"))
        assertEquals("", seedPassword(ConnectionState.Failed("Password required", true), "old"))
        assertEquals("old", seedPassword(ConnectionState.Failed("OBS ended this session (kicked). Connect again from Settings.", true), "old"))
        assertEquals("old", seedPassword(ConnectionState.Failed("This OBS version speaks an unsupported protocol version.", true), "old"))
        assertEquals("old", seedPassword(ConnectionState.Failed("Session invalidated", true), "old"))
        assertEquals("old", seedPassword(ConnectionState.Failed("Wrong password", false), "old"))
        assertEquals("old", seedPassword(ConnectionState.Connected, "old"))
        assertEquals("old", seedPassword(ConnectionState.Failed("refused", false), "old"))
        assertEquals("old", seedPassword(ConnectionState.Disconnected, "old"))
        assertEquals("old", seedPassword(ConnectionState.Connecting, "old"))
        assertEquals("", seedPassword(ConnectionState.Connected, ""))
    }

    @Test fun failureReachesFormUnlessSetupIsEdited() {
        assertTrue(!shouldApplyFailureToSetup(UiScreen.Setup, true))
        assertTrue(shouldApplyFailureToSetup(UiScreen.Setup, false))
        assertTrue(shouldApplyFailureToSetup(UiScreen.Main, true))
        assertTrue(shouldApplyFailureToSetup(UiScreen.Main, false))
        assertTrue(!shouldApplyFailureToSetup(UiScreen.Settings, true))
        assertTrue(shouldApplyFailureToSetup(UiScreen.Settings, false))
        assertTrue(shouldApplyFailureToSetup(UiScreen.About, true))
    }

    @Test fun initialScreenOnlyWhenNoServerSavedOrDraft() {
        assertTrue(showsInitialScreen(savedExists = false, draftExists = false))
        assertTrue(!showsInitialScreen(savedExists = true, draftExists = false))
        assertTrue(!showsInitialScreen(savedExists = false, draftExists = true))
        assertTrue(!showsInitialScreen(savedExists = true, draftExists = true))
    }

    @Test fun settingsDirtyComparesAgainstBaseDetails() {
        assertTrue(!settingsDirty("ws://h:4455", "pw", "ws://h:4455", "pw"))
        assertTrue(settingsDirty("ws://h2:4455", "pw", "ws://h:4455", "pw"))
        assertTrue(settingsDirty("ws://h:4455", "pw2", "ws://h:4455", "pw"))
        assertTrue(!settingsDirty("", "", null, null))
        assertTrue(settingsDirty("ws://h:4455", "", null, null))
        // Wrong-password seed clears the base password: retyping it is a change, an untouched empty field is not.
        assertTrue(!settingsDirty("ws://h:4455", "", "ws://h:4455", ""))
        assertTrue(settingsDirty("ws://h:4455", "old", "ws://h:4455", ""))
    }

    @Test fun disconnectedReachesFormOnlyForUnexpectedLossWithTarget() {
        assertTrue(disconnectedAppliesToSetup(UiScreen.Setup, false, true, true))
        assertTrue(disconnectedAppliesToSetup(UiScreen.Main, true, true, true))
        assertTrue(!disconnectedAppliesToSetup(UiScreen.Setup, true, true, true) &&
            !disconnectedAppliesToSetup(UiScreen.Setup, false, false, true) &&
            !disconnectedAppliesToSetup(UiScreen.Setup, false, true, false) &&
            !disconnectedAppliesToSetup(UiScreen.Setup, false, false, false))
    }

    @Test fun intentStillCurrentRejectsSupersededWork() {
        assertTrue(intentStillCurrent(3, 3))
        assertTrue(!intentStillCurrent(3, 4))
        assertTrue(!intentStillCurrent(3, 2))
    }

    @Test fun closeSettingsCancelsDraftOnlyWithSavedServer() {
        assertTrue(shouldCancelDraftOnClose(savedExists = true))
        assertTrue(!shouldCancelDraftOnClose(savedExists = false))
    }

    @Test fun cancelledPreviewLoopNeverRestarts() {
        assertTrue(shouldRestartPreviewLoop(jobActive = true, previewActiveNow = true))
        assertTrue(!shouldRestartPreviewLoop(jobActive = false, previewActiveNow = true))
        assertTrue(!shouldRestartPreviewLoop(jobActive = true, previewActiveNow = false))
        assertTrue(!shouldRestartPreviewLoop(jobActive = false, previewActiveNow = false))
    }

    @Test fun cancellingPreviewJobDoesNotBlockSuccessor() {
        assertTrue(previewJobBlocksStart(jobActive = true, jobCancelled = false))
        assertTrue(!previewJobBlocksStart(jobActive = true, jobCancelled = true))
        assertTrue(!previewJobBlocksStart(jobActive = false, jobCancelled = false))
        assertTrue(!previewJobBlocksStart(jobActive = false, jobCancelled = true))
    }

    @Test fun connectedRoutesSetupAndPendingSaveSettingsOnly() {
        assertTrue(shouldRouteConnectedToMain(UiScreen.Setup, pendingSave = false, hasTarget = true))
        assertTrue(!shouldRouteConnectedToMain(UiScreen.Setup, pendingSave = false, hasTarget = false))
        assertTrue(shouldRouteConnectedToMain(UiScreen.Settings, pendingSave = true, hasTarget = true))
        assertTrue(!shouldRouteConnectedToMain(UiScreen.Settings, pendingSave = false, hasTarget = true))
        assertTrue(!shouldRouteConnectedToMain(UiScreen.Main, pendingSave = true, hasTarget = true))
        assertTrue(!shouldRouteConnectedToMain(UiScreen.About, pendingSave = false, hasTarget = true))
    }

    @Test fun pendingSaveRouteSurvivesNonAuthRetriesUntilResolved() {
        // Settings Save while OBS is down: first failure is non-auth, manager keeps retrying.
        assertTrue(nextPendingSaveRoute(route = true, conn = ConnectionState.Failed("Can't connect: refused", authFailed = false)))
        assertTrue(nextPendingSaveRoute(route = true, conn = ConnectionState.Connecting))
        assertTrue(nextPendingSaveRoute(route = true, conn = ConnectionState.Disconnected))
        // Resolved or terminal: route ends.
        assertTrue(!nextPendingSaveRoute(route = true, conn = ConnectionState.Connected))
        assertTrue(!nextPendingSaveRoute(route = true, conn = ConnectionState.Failed("Wrong password", authFailed = true)))
        assertTrue(!nextPendingSaveRoute(route = true, conn = ConnectionState.Failed("OBS ended this session (kicked). Tap Retry to connect again.", authFailed = true)))
        // No attempt pending: stays unset.
        assertTrue(!nextPendingSaveRoute(route = false, conn = ConnectionState.Failed("Can't connect: refused", authFailed = false)))
        assertTrue(!nextPendingSaveRoute(route = false, conn = ConnectionState.Connected))
    }

    @Test fun pendingSaveClearOnDisconnectedGatedBySaveGeneration() {
        // The stale-clear disconnect recorded against the current save must not clear it,
        // whether the collector processes it before or after the save re-asserts pendingSave.
        assertFalse(shouldClearPendingSaveOnDisconnected(pendingGen = 3, staleClearGen = 3))
        // No stale-clear recorded, or one from an older save attempt: a plain disconnect clears.
        assertTrue(shouldClearPendingSaveOnDisconnected(pendingGen = 3, staleClearGen = 0))
        assertTrue(shouldClearPendingSaveOnDisconnected(pendingGen = 4, staleClearGen = 3))
        assertTrue(shouldClearPendingSaveOnDisconnected(pendingGen = 0, staleClearGen = 0))
    }

    @Test fun pendingSaveReassertOnlyWhileConnecting() {
        assertTrue(shouldReassertPendingSave(ConnectionState.Connecting))
        assertTrue(!shouldReassertPendingSave(ConnectionState.Disconnected))
        assertTrue(!shouldReassertPendingSave(ConnectionState.Connected))
        assertTrue(!shouldReassertPendingSave(ConnectionState.Failed("Can't connect: refused", authFailed = false)))
        assertTrue(!shouldReassertPendingSave(ConnectionState.Failed("Wrong password", authFailed = true)))
    }

    @Test fun authFailureRoutesToSetupOnlyFromMainWithoutSaved() {
        assertTrue(shouldRouteAuthFailureToSetup(UiScreen.Main, savedExists = false))
        assertTrue(!shouldRouteAuthFailureToSetup(UiScreen.Main, savedExists = true))
        assertTrue(!shouldRouteAuthFailureToSetup(UiScreen.Settings, savedExists = false))
        assertTrue(!shouldRouteAuthFailureToSetup(UiScreen.Setup, savedExists = false))
        assertTrue(!shouldRouteAuthFailureToSetup(UiScreen.About, savedExists = false))
    }

    @Test fun programChangeToNewSceneClearsStaleFrame() {
        assertTrue(shouldClearPreviewOnProgramChange("A", "B"))
        assertTrue(shouldClearPreviewOnProgramChange(null, "B"))
        assertTrue(!shouldClearPreviewOnProgramChange("A", "A"))
        // Null is handled by the existing clear-and-cancel path, not this one.
        assertTrue(!shouldClearPreviewOnProgramChange("A", null))
        assertTrue(!shouldClearPreviewOnProgramChange(null, null))
    }

    @Test fun awaitSwitchWithinBoundsAWedgedSwitch() = runBlocking {
        val wedged = launch { delay(60_000L) }
        assertFalse(awaitSwitchWithin(wedged, 50L))
        wedged.cancel()
        assertTrue(awaitSwitchWithin(launch { }, 1_000L))
    }

    @Test fun awaitSwitchWithinCancelsJobOnTimeout() = runBlocking {
        val wedged = launch { delay(60_000L) }
        assertFalse(awaitSwitchWithin(wedged, 50L))
        assertTrue(wedged.isCancelled)
    }

    @Test fun staleAuthFailureNeedsIntentAndAuthFailure() {
        assertTrue(hasStaleAuthFailureState(true, ConnectionState.Failed("Wrong password", true)))
        assertTrue(!hasStaleAuthFailureState(false, ConnectionState.Failed("Wrong password", true)))
        assertTrue(!hasStaleAuthFailureState(true, ConnectionState.Failed("unreachable", false)))
        assertTrue(!hasStaleAuthFailureState(true, ConnectionState.Connected))
        assertTrue(!hasStaleAuthFailureState(true, ConnectionState.Connecting))
        assertTrue(!hasStaleAuthFailureState(true, ConnectionState.Disconnected))
    }

    @Test fun previewStaleThresholdScalesWithInterval() {
        assertEquals(3_000L, previewStaleThresholdMs(100))
        assertEquals(3_000L, previewStaleThresholdMs(1000))
        assertEquals(4_000L, previewStaleThresholdMs(1500))
        assertEquals(11_000L, previewStaleThresholdMs(5000))
    }

    @Test fun previewPredecessorWaitIsBounded() {
        val startNs = 1_000_000_000L
        assertFalse(previewPredecessorWaitTimedOut(startNs, startNs, PREVIEW_PREDECESSOR_WAIT_MS))
        assertFalse(previewPredecessorWaitTimedOut(startNs, startNs + PREVIEW_PREDECESSOR_WAIT_MS * 1_000_000L - 1, PREVIEW_PREDECESSOR_WAIT_MS))
        assertTrue(previewPredecessorWaitTimedOut(startNs, startNs + PREVIEW_PREDECESSOR_WAIT_MS * 1_000_000L, PREVIEW_PREDECESSOR_WAIT_MS))
        assertTrue(previewPredecessorWaitTimedOut(startNs, startNs + 60_000L * 1_000_000L, PREVIEW_PREDECESSOR_WAIT_MS))
    }

    @Test fun previewSuccessorStartsStaleOnlyOverAnExistingFrame() {
        assertTrue(previewStaleAtLoopStart(hasFrame = true))
        assertFalse(previewStaleAtLoopStart(hasFrame = false))
    }

    @Test fun previewWaitUsesIntervalAfterGoodFrameAndFloorsBackoff() {
        assertEquals(1000L, previewWaitMs(true, 100L, 1000))
        assertEquals(100L, previewWaitMs(true, 2000L, 100))
        assertEquals(1000L, previewWaitMs(false, 100L, 1000))
        assertEquals(2000L, previewWaitMs(false, 2000L, 1000))
        assertEquals(5000L, previewWaitMs(false, 2000L, 5000))
    }

    @Test fun previewBackoffDoublesCappedAt2000() {
        assertEquals(200L, nextPreviewBackoffMs(100L))
        assertEquals(400L, nextPreviewBackoffMs(200L))
        assertEquals(2000L, nextPreviewBackoffMs(1500L))
        assertEquals(2000L, nextPreviewBackoffMs(2000L))
    }

    @Test fun snackbarQueueDropsOldestWhenFull() = runBlocking {
        val q = SnackbarQueue()
        repeat(65) { q.enqueue("m$it") }
        assertEquals("m1", withTimeout(1_000) { q.events.first() })
    }

    @Test fun snackbarQueueReemitsUntilShownThenNeverReplays() = runBlocking {
        val q = SnackbarQueue()
        q.enqueue("a")
        // Collector cancelled mid-show (app backgrounded): emit never returned, message stays queued.
        withTimeoutOrNull(150) { q.events.collect { delay(10_000) } }
        val shown = mutableListOf<String>()
        val job = launch { q.events.collect { shown.add(it) } }
        delay(200); job.cancel(); job.join()
        assertEquals(listOf("a"), shown)
        // Fully shown: a later collector must not replay it.
        assertEquals(null, withTimeoutOrNull(200) { q.events.first() })
    }
}
