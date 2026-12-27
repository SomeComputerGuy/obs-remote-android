package io.github.somecomputerguy.obsremote
import org.junit.Assert.assertEquals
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

    @Test
    fun localNetworkPermissionOnlyOnAndroid17() {
        val lan = "android.permission.ACCESS_LOCAL_NETWORK"; val notify = "android.permission.POST_NOTIFICATIONS"
        assertEquals(emptyList<String>(), connectPermissions(32))
        assertEquals(listOf(notify), connectPermissions(33))
        assertEquals(listOf(notify), connectPermissions(36))
        assertEquals(listOf(lan, notify), connectPermissions(37))
    }
}
