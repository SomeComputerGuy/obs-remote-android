package io.github.somecomputerguy.obsremote
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class ConnectionServiceLogicTest {
    @Test fun disconnectIntentCurrentWhenTokenAndFingerprintMatch() {
        assertFalse(disconnectIntentStale(3L, "fp-a", 3L, "fp-a"))
    }
    @Test fun sessionFingerprintIsHashedTargetUrlOnly() {
        // No connection state / scenesLoaded in the fingerprint: Connecting->Connected
        // and scenesLoaded flips since the notification was built cannot stale Disconnect.
        // The fingerprint is a SHA-256 hash, never the raw URL (userinfo/query must not
        // reach the notification PendingIntent extras posted to SystemUI).
        val fp = sessionFingerprintFor("ws://user:secret@a:4455/?token=x")
        assertFalse(fp.contains("secret"))
        assertFalse(fp.contains("token"))
        assertFalse(fp.contains("a:4455"))
        assertTrue(fp.length == 64)
        assertTrue(sessionFingerprintFor("ws://a:4455") == sessionFingerprintFor("ws://a:4455"))
        assertTrue(sessionFingerprintFor("ws://a:4455") != sessionFingerprintFor("ws://b:4455"))
        assertTrue(sessionFingerprintFor(null) != sessionFingerprintFor("ws://a:4455"))
        assertFalse(disconnectIntentStale(3L, sessionFingerprintFor("ws://a:4455"), 3L, sessionFingerprintFor("ws://a:4455")))
    }
    @Test fun disconnectIntentStaleAfterNormalStartBumpedToken() {
        assertTrue(disconnectIntentStale(3L, "fp-a", 4L, "fp-a"))
    }
    @Test fun disconnectIntentStaleWhenTargetUrlChanged() {
        assertTrue(disconnectIntentStale(3L, "fp-a", 3L, "fp-b"))
    }
    @Test fun disconnectIntentStaleWhenExtrasMissing() {
        assertTrue(disconnectIntentStale(-1L, null, 0L, "fp-a"))
        assertTrue(disconnectIntentStale(0L, null, 0L, "fp-a"))
    }
    @Test fun notificationPostStaleWhenTokenTextFingerprintOrStoppedChanged() {
        assertFalse(notificationPostStale(3L, "t", "f", 3L, "t", "f", false))
        assertTrue(notificationPostStale(3L, "t", "f", 4L, "t", "f", false))
        assertTrue(notificationPostStale(3L, "t", "f", 3L, "t2", "f", false))
        assertTrue(notificationPostStale(3L, "t", "f", 3L, "t", "f2", false))
        assertTrue(notificationPostStale(3L, "t", "f", 3L, "t", "f", true))
    }
    @Test fun activeNotificationIdDetectedAmongOthers() {
        assertTrue(isNotificationActive(listOf(1, 7, 9), 1))
        assertTrue(isNotificationActive(listOf(7, 1), 1))
        assertFalse(isNotificationActive(listOf(7, 9), 1))
        assertFalse(isNotificationActive(emptyList(), 1))
    }
}
