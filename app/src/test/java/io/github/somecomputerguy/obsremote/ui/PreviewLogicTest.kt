package io.github.somecomputerguy.obsremote.ui

import io.github.somecomputerguy.obsremote.obs.ConnectionState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
    }

    @Test fun enqueueSnackbarDropsOldestWhenBufferFull() = runBlocking {
        val ch = Channel<String>(2)
        enqueueSnackbar(ch, "a")
        enqueueSnackbar(ch, "b")
        enqueueSnackbar(ch, "c")
        assertEquals("b", ch.receive())
        assertEquals("c", ch.receive())
        enqueueSnackbar(ch, "d")
        assertEquals("d", ch.receive())
    }
}
