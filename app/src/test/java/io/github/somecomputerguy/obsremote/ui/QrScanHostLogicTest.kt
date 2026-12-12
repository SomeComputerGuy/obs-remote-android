package io.github.somecomputerguy.obsremote.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrScanHostLogicTest {

    private val permissionError = "Camera permission is needed to scan the code."
    private val unavailableError = "Camera could not be started."

    @Test
    fun resumeClearsPermissionErrorOnly() {
        assertTrue(shouldClearCameraErrorOnResume(permissionError, permissionError))
        assertFalse(shouldClearCameraErrorOnResume(unavailableError, permissionError))
        assertFalse(shouldClearCameraErrorOnResume(null, permissionError))
        assertFalse(shouldClearCameraErrorOnResume("", permissionError))
    }
}
