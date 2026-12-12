package io.github.somecomputerguy.obsremote.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutLicensesTest {
    @Test fun everyShippedDependencyIsListed() {
        val names = OSS_DEPENDENCIES.map { it.name }.toString()
        for (expected in listOf("Activity", "Lifecycle", "Compose UI", "Material 3", "CameraX", "Kotlin", "Coroutines", "OkHttp", "ZXing", "qr_code_scanner")) {
            assertTrue("missing $expected in $names", names.contains(expected))
        }
    }

    @Test fun entriesAreCompleteAndUnique() {
        assertEquals(OSS_DEPENDENCIES.size, OSS_DEPENDENCIES.map { it.name }.toSet().size)
        for (dep in OSS_DEPENDENCIES) {
            assertTrue(dep.name.isNotBlank())
            assertTrue(dep.version.matches(Regex("""\d+\.\d+\.\d+.*""")))
            assertTrue(dep.url.startsWith("https://"))
        }
    }

    @Test fun linkTargets() {
        assertEquals("https://github.com/SomeComputerGuy/obs-remote-android", ABOUT_SOURCE_URL)
        assertEquals("https://github.com/Niek/obs-web", ABOUT_OBS_WEB_URL)
    }
}
