package io.github.somecomputerguy.obsremote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkInfoTest {
    @Test fun parseIpv4Valid() {
        assertEquals(0xC0A8012AL, parseIpv4("192.168.1.42"))
        assertEquals(0L, parseIpv4("0.0.0.0"))
        assertEquals(0xFFFFFFFFL, parseIpv4("255.255.255.255"))
    }

    @Test fun parseIpv4Invalid() {
        for (bad in listOf("", "192.168.1", "192.168.1.1.1", "256.1.1.1", "192.168.01.1", "192.168.1.a", "192.168..1", "my-pc.local", "::1", "192.168.1.1 ", " 192.168.1.1", "192.168.1.-1")) {
            assertNull(bad, parseIpv4(bad))
        }
    }

    @Test fun privateRanges() {
        for (yes in listOf("10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.1", "192.168.0.1")) assertTrue(yes, isPrivateIpv4(yes))
        for (no in listOf("9.255.255.255", "11.0.0.1", "172.15.0.1", "172.32.0.1", "192.167.0.1", "192.169.0.1", "8.8.8.8", "169.254.1.1", "100.64.0.1", "1.2.3.4", "host")) assertFalse(no, isPrivateIpv4(no))
    }

    @Test fun obsHostExtraction() {
        assertEquals("192.168.1.10", obsHost("ws://192.168.1.10:4455"))
        assertEquals("192.168.1.10", obsHost("192.168.1.10:4455"))
        assertEquals("192.168.1.10", obsHost("192.168.1.10"))
        assertEquals("obs.local", obsHost("wss://obs.local"))
        assertEquals("::1", obsHost("ws://[::1]:4455"))
        assertEquals("192.168.1.10", obsHost("ws://user@192.168.1.10:4455/path?q=1"))
        assertNull(obsHost(""))
        assertNull(obsHost("ws://"))
        assertNull(obsHost("ws://:4455"))
    }

    @Test fun differentNetworkBasic() {
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "ws://192.168.1.10:4455"))
        assertTrue(isDifferentNetwork("192.168.1.42", 24, "ws://192.168.2.10:4455"))
        assertTrue(isDifferentNetwork("192.168.1.42", null, "192.168.2.10"))
        assertTrue(isDifferentNetwork("10.0.0.5", 8, "192.168.1.10"))
        assertFalse(isDifferentNetwork("10.0.0.5", 8, "10.9.9.9"))
    }

    @Test fun differentNetworkPrefix() {
        assertFalse(isDifferentNetwork("192.168.1.42", 16, "ws://192.168.2.10"))
        assertTrue(isDifferentNetwork("192.168.1.42", 16, "ws://10.168.2.10"))
        assertTrue(isDifferentNetwork("192.168.1.130", 25, "ws://192.168.1.10"))
        assertFalse(isDifferentNetwork("192.168.1.130", 25, "ws://192.168.1.200"))
        assertFalse(isDifferentNetwork("192.168.1.42", 32, "ws://192.168.1.42"))
        assertTrue(isDifferentNetwork("192.168.1.42", 32, "ws://192.168.1.43"))
        assertTrue(isDifferentNetwork("192.168.1.42", 0, "ws://192.168.2.10"))
        assertTrue(isDifferentNetwork("192.168.1.42", 99, "ws://192.168.2.10"))
    }

    @Test fun differentNetworkNoHintCases() {
        assertFalse(isDifferentNetwork(null, 24, "ws://192.168.2.10"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, null))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "ws://obs.local:4455"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "ws://8.8.8.8:4455"))
        assertFalse(isDifferentNetwork("8.8.8.8", 24, "ws://192.168.2.10"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "ws://[::1]:4455"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, ""))
        assertFalse(isDifferentNetwork("not-an-ip", 24, "ws://192.168.2.10"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "wss://192.168.2.10"))
        assertFalse(isDifferentNetwork("192.168.1.42", 24, "WSS://192.168.2.10"))
        assertTrue(isDifferentNetwork("192.168.1.42", 24, "WS://192.168.2.10"))
    }

    @Test fun normalizeSsidCases() {
        assertEquals("HomeNet", normalizeSsid("\"HomeNet\""))
        assertEquals("HomeNet", normalizeSsid("HomeNet"))
        assertEquals("My Net", normalizeSsid(" \"My Net\" "))
        assertNull(normalizeSsid(null))
        assertNull(normalizeSsid(""))
        assertNull(normalizeSsid("\"\""))
        assertNull(normalizeSsid("<unknown ssid>"))
        assertNull(normalizeSsid("\"<unknown ssid>\""))
    }
}
