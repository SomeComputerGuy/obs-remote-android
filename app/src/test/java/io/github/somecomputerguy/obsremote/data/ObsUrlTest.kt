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
        "ws://obs.example.com/" to "ws://obs.example.com:4455/",
        "wss://obs.example.com/" to "wss://obs.example.com/",
        "ws://obs.example.com/ws#frag" to null,
        "ws://obs.example.com#frag" to null,
        "ws://obs.example.com?token=abc" to "ws://obs.example.com:4455?token=abc",
        "wss://obs.example.com?token=abc" to "wss://obs.example.com?token=abc",
        "ws://obs.example.com:abc" to null,
        "ws://obs.example.com:99999" to null,
        "ws://obs.example.com:99999999999999999999" to null,
        "ws://user:pass@obs.example.com:4455" to null,
        "wss://obs.example.com:443" to "wss://obs.example.com:443",
        "ws://obs.example.com:80" to "ws://obs.example.com:80",
        "ws:///192.168.1.10:9999" to null,
        "//192.168.1.10:9999" to null,
        "ws:////192.168.1.10:9999" to null,
        "ws://obs .example.com" to null,
        "192.168.1. 10" to null,
        "ws://obs.example.com/w s" to null,
        "ws://obs.example.com:٤٤٥٥" to null,
        "ws://obs.example.com:４４５５" to null,
        "obs.example.com:١٢٣٤" to null,
        "ws://good.example.com%40evil.example.com:4455" to null,
        "ws://obs%2Fevil.example.com:4455" to null,
        "ws://obs.example.com%3A4455" to null,
        "ws://[fd00::1]junk" to null,
        "ws://[fd00::1]junk:4455" to null,
        "ws://secret＠obs.example.com" to null,
        "ws://obs.example.com／evil.com" to null,
        "ws://obs.example.com：4455" to null,
        "ws://obs.example.com＼evil" to null,
        "ws://obs？evil.example.com" to null,
        "ws://obs＃evil.example.com" to null,
        "ws://obs％evil.example.com" to null,
        "ws://obs［evil.example.com" to null,
        "ws://obs］evil.example.com" to null,
        "ws://obs　example.com" to null,
        "fd00::1" to null,
        "ws://[fd00::1" to null,
        "ws://ｅｘａｍｐｌｅ.com" to "ws://example.com:4455",
        "ws://münchen.de" to "ws://xn--mnchen-3ya.de:4455",
        "ws://good.example.com;secret" to null,
        "ws://good.example.com:4455;secret" to null,
        "ws://good.example.com；secret" to null,
        "ws://obs；example.com:4455" to null,
    )

    @Test
    fun normalizeTable() {
        for ((input, expected) in cases) {
            assertEquals("input <$input>", expected, ObsUrl.normalize(input))
        }
    }

    @Test
    fun unicodeFormatAndSlashLikeCharsInHostRejected() {
        val bad = listOf('​', '‌', '‍', '‎', '‏', '⁠', '﻿', '­', '‮', '؜', '᠎', ' ', ' ', '⁄', '∕')
        for (c in bad) assertEquals("U+%04X".format(c.code), null, ObsUrl.normalize("ws://obs${c}example.com"))
    }

    @Test
    fun supplementaryFormatAndVariationSelectorsInHostRejected() {
        val bad = listOf("𝅳", "󠀁", "️", "󠈀")
        for (s in bad) assertEquals("cp U+%X".format(s.codePointAt(0)), null, ObsUrl.normalize("ws://obs${s}example.com"))
    }
}
