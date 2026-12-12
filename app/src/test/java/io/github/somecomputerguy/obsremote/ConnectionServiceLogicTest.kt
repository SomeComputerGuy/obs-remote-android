package io.github.somecomputerguy.obsremote
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class ConnectionServiceLogicTest {
    @Test fun disconnectIntentCurrentWhenTokenAndFingerprintMatch() {
        assertFalse(disconnectIntentStale(3L, "ws://a:4455", 3L, "ws://a:4455"))
    }
    @Test fun sessionFingerprintIsTargetUrlOnly() {
        // No connection state / scenesLoaded in the fingerprint: Connecting->Connected
        // and scenesLoaded flips since the notification was built cannot stale Disconnect.
        assertTrue(sessionFingerprintFor("ws://a:4455") == "ws://a:4455")
        assertTrue(sessionFingerprintFor("ws://a:4455") != sessionFingerprintFor("ws://b:4455"))
        assertFalse(disconnectIntentStale(3L, sessionFingerprintFor("ws://a:4455"), 3L, sessionFingerprintFor("ws://a:4455")))
    }
    @Test fun disconnectIntentStaleAfterNormalStartBumpedToken() {
        assertTrue(disconnectIntentStale(3L, "ws://a:4455", 4L, "ws://a:4455"))
    }
    @Test fun disconnectIntentStaleWhenTargetUrlChanged() {
        assertTrue(disconnectIntentStale(3L, "ws://a:4455", 3L, "ws://b:4455"))
    }
    @Test fun disconnectIntentStaleWhenExtrasMissing() {
        assertTrue(disconnectIntentStale(-1L, null, 0L, "ws://a:4455"))
        assertTrue(disconnectIntentStale(0L, null, 0L, "ws://a:4455"))
    }
    @Test fun notificationPostStaleWhenTextFingerprintOrStoppedChanged() {
        assertFalse(notificationPostStale("t", "f", "t", "f", false))
        assertTrue(notificationPostStale("t", "f", "t2", "f", false))
        assertTrue(notificationPostStale("t", "f", "t", "f2", false))
        assertTrue(notificationPostStale("t", "f", "t", "f", true))
    }
}
