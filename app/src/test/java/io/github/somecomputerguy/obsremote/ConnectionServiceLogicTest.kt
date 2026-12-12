package io.github.somecomputerguy.obsremote
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class ConnectionServiceLogicTest {
    @Test fun disconnectIntentCurrentWhenTokenAndFingerprintMatch() {
        assertFalse(disconnectIntentStale(3L, "ws://a:4455|Connected|true", 3L, "ws://a:4455|Connected|true"))
    }
    @Test fun disconnectIntentStaleAfterNormalStartBumpedToken() {
        assertTrue(disconnectIntentStale(3L, "ws://a:4455|Connecting|false", 4L, "ws://a:4455|Connecting|false"))
    }
    @Test fun disconnectIntentStaleWhenSessionChangedSinceNotificationBuilt() {
        assertTrue(disconnectIntentStale(3L, "ws://a:4455|Connected|true", 3L, "ws://a:4455|Connecting|false"))
        assertTrue(disconnectIntentStale(3L, "ws://a:4455|Connected|true", 3L, "ws://b:4455|Connected|true"))
    }
    @Test fun disconnectIntentStaleWhenExtrasMissing() {
        assertTrue(disconnectIntentStale(-1L, null, 0L, "ws://a:4455|Connected|true"))
        assertTrue(disconnectIntentStale(0L, null, 0L, "ws://a:4455|Connected|true"))
    }
}
