package io.github.somecomputerguy.obsremote
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
class MainActivityLogicTest {
    @Test fun notificationLaunchAllowedOnlyWhenNotAskedAndNotPending() {
        assertTrue(notificationLaunchAllowed(false, false))
        assertFalse(notificationLaunchAllowed(true, false))
        assertFalse(notificationLaunchAllowed(false, true))
        assertFalse(notificationLaunchAllowed(true, true))
    }
}
