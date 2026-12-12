package io.github.somecomputerguy.obsremote.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsScreenLogicTest {

    @Test fun saveDirtyUnreadableBaselineIsAlwaysDirty() {
        // Stored password is "" when unreadable, so an unchanged (incl. correct empty) entry still differs.
        assertTrue(settingsSaveDirty("ws://h:4455", "", "ws://h:4455", "", passwordUnreadable = true))
        assertTrue(settingsSaveDirty("ws://h:4455", "pw", "ws://h:4455", "", passwordUnreadable = true))
        assertTrue(settingsSaveDirty("", "", null, null, passwordUnreadable = true))
    }

    @Test fun saveDirtyReadableMatchesSettingsDirty() {
        assertFalse(settingsSaveDirty("ws://h:4455", "pw", "ws://h:4455", "pw", passwordUnreadable = false))
        assertTrue(settingsSaveDirty("ws://h2:4455", "pw", "ws://h:4455", "pw", passwordUnreadable = false))
        assertTrue(settingsSaveDirty("ws://h:4455", "pw2", "ws://h:4455", "pw", passwordUnreadable = false))
        assertFalse(settingsSaveDirty("", "", null, null, passwordUnreadable = false))
    }

    @Test fun saveEnabledOnlyWhenDirtyAndNotInProgress() {
        assertTrue(settingsSaveEnabled(dirty = true, saveInProgress = false))
        assertTrue(!settingsSaveEnabled(dirty = true, saveInProgress = true))
        assertTrue(!settingsSaveEnabled(dirty = false, saveInProgress = false))
        assertTrue(!settingsSaveEnabled(dirty = false, saveInProgress = true))
    }

    @Test fun qrScanSaverRoundTripsScannerState() {
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val original = QrScanUiState().apply {
            showScanner = true
            cameraError = "camera needed"
            permanentlyDenied = true
        }
        val saved = with(qrScanUiStateSaver) { scope.save(original) }
        val restored = qrScanUiStateSaver.restore(saved!!)!!
        assertTrue(restored.showScanner)
        assertEquals("camera needed", restored.cameraError)
        assertTrue(restored.permanentlyDenied)

        val closed = QrScanUiState()
        val restoredClosed = qrScanUiStateSaver.restore(with(qrScanUiStateSaver) { scope.save(closed) }!!)!!
        assertFalse(restoredClosed.showScanner)
        assertEquals(null, restoredClosed.cameraError)
        assertFalse(restoredClosed.permanentlyDenied)
    }
}
