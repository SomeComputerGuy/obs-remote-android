package io.github.somecomputerguy.obsremote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ObsUrlTest {
    private val cases: List<Pair<String, String?>> = listOf(
        "192.168.1.10" to "ws://192.168.1.10:4455",
        "obs.example.com:4455" to "ws://obs.example.com:4455",
        "WSS://obs.example.com/ws" to "wss://obs.example.com/ws",
        "ws://[fd00::1]" to "ws://[fd00::1]:4455",
        "http://x" to null,
        "ws://:4455" to null,
        "host:99999" to null,
        "  " to null,
        "  192.168.1.10  " to "ws://192.168.1.10:4455",
        "my-host.example.com" to "ws://my-host.example.com:4455",
        "wss://obs.example.com:8443/ws" to "wss://obs.example.com:8443/ws",
        "ws://" to null,
        "::::" to null,
        "" to null,
        "ws://obs.example.com:4455" to "ws://obs.example.com:4455",
        "wss://obs.example.com" to "wss://obs.example.com",
        "ws://obs.example.com/ws?token=abc" to "ws://obs.example.com:4455/ws?token=abc",
        "https://obs.example.com" to null,
        "ws://user@obs.example.com" to null,
        "ws://obs.example.com:0" to null,
        "  wss://obs.example.com/ws  " to "wss://obs.example.com/ws",
        "[fd00::1]:4455" to "ws://[fd00::1]:4455",
        "ws://[fd00::1]:8443/ws" to "ws://[fd00::1]:8443/ws",
        "ftp://obs.example.com" to null,
        "obs.example.com:99999" to null,
        "ws://obs.example.com:65535" to "ws://obs.example.com:65535",
        "my_obs.local" to "ws://my_obs.local:4455",
        "ws://[fe80::1%25wlan0]" to null,
        "192.168.1.10:" to null,
        "ws://[fd00::1]:" to null,
        "ws://@[fd00::1]" to null,
        "ws://host\\:4455" to null,
        "host\\:4455" to null,
        "ws://[fd00::1]\\:4455" to null,
    )

    @Test
    fun normalizeTable() {
        for ((input, expected) in cases) {
            assertEquals("input <$input>", expected, ObsUrl.normalize(input))
        }
    }
}
