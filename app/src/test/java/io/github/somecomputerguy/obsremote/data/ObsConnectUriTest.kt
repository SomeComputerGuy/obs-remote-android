package io.github.somecomputerguy.obsremote.data
import org.junit.Assert.assertEquals
import org.junit.Test
class ObsConnectUriTest {
    private data class Case(val input: String, val url: String?, val password: String?)
    private val cases = listOf(
        Case("obsws://192.168.1.10:4455/secret", "ws://192.168.1.10:4455", "secret"),
        Case("obsws://192.168.1.10:4455", "ws://192.168.1.10:4455", ""),
        Case("obsws://192.168.1.10:4455/", "ws://192.168.1.10:4455", ""),
        Case("OBSWs://obs.local:4455/pw", "ws://obs.local:4455", "pw"),
        Case("obsws://192.168.1.10:4455/p%20a%2Fs%25s%3Aw%40rd", "ws://192.168.1.10:4455", "p a/s%s:w@rd"),
        Case("obsws://192.168.1.10:4455/caf%C3%A9%20%E2%98%83", "ws://192.168.1.10:4455", "café ☃"),
        Case("obsws://192.168.1.10:4455/a+b", "ws://192.168.1.10:4455", "a+b"),
        Case("obsws://[fd00::1]:4455/pw", "ws://[fd00::1]:4455", "pw"),
        Case("  obsws://192.168.1.10:4455/pw  ", "ws://192.168.1.10:4455", "pw"),
        Case("ws://192.168.1.10:4455/pw", null, null),
        Case("http://192.168.1.10:4455/pw", null, null),
        Case("", null, null),
        Case("hello world", null, null),
        Case("obsws://", null, null),
        Case("obsws://:4455/pw", null, null),
        Case("obsws://192.168.1.10/pw", null, null),
        Case("obsws://192.168.1.10:0/pw", null, null),
        Case("obsws://192.168.1.10:99999/pw", null, null),
        Case("obsws://192.168.1.10:4455/a/b", null, null),
        Case("obsws://192.168.1.10:4455/pw?x=1", null, null),
        Case("obsws://user@192.168.1.10:4455/pw", null, null),
        Case("obsws://192.168.1.10:4455/%zz", null, null),
        Case("obsws://192.168.1.10:4455/%C3%28", null, null),
        Case("obsws://fe80::1:4455/pw", "ws://[fe80::1]:4455", "pw"),
        Case("obsws://fd00::1:4455/pw", "ws://[fd00::1]:4455", "pw"),
        Case("obsws://192.168.1.10:4455/p:ss@w-r_d.!~", "ws://192.168.1.10:4455", "p:ss@w-r_d.!~"),
        Case("obsws://192.168.1.10:4455/café", "ws://192.168.1.10:4455", "café"),
        Case("obsws://192.168.1.10:4455/pw%", null, null),
        Case("obsws://192.168.1.10:4455/pw%2", null, null),
        Case("obsws://192.168.1.10:4455/p w", null, null),
        Case("obsws://192.168.1.10:4455/p\tw", null, null),
        Case("obsws://192.168. 1.10:4455/pw", null, null),
        Case("obsws://[fd00::1/pw", null, null),
        Case("obsws://[fd00::1]4455/pw", null, null),
        Case("obsws://[fd00::1]:/pw", null, null),
        Case("obsws://[fd00::1]:abc/pw", null, null),
        Case("obsws://fe80::1:abc/pw", null, null),
        Case("obsws://fe80::1:99999/pw", null, null),
        Case("obsws://gg::hh:4455/pw", null, null),
        Case("obsws://192.168.1.10:٤٤٥٥/pw", null, null),
        Case("obsws://192.168.1.10:４４５５/pw", null, null),
        Case("obsws://192.168.1.10:4455/%４１", null, null),
        Case("obsws://192.168.1.10:4455/%٤١", null, null),
        Case("obsws://192.168.1.10:4455/%4１", null, null),
        Case("obsws://trusted%40attacker.example:4455/pw", null, null),
        Case("obsws://192.168.1.10%3A4455/pw", null, null),
        Case("obsws://[fd00::1]junk:4455/pw", null, null),
    )
    @Test fun parseTable() { for (c in cases) { val got = ObsConnectUri.parse(c.input); assertEquals("input <${c.input}> url", c.url, got?.url); assertEquals("input <${c.input}> password", c.password, got?.password) } }
    @Test fun unpairedSurrogatesRejected() {
        val hi = 0xD800.toChar()
        val lo = 0xDC00.toChar()
        val prefix = "obsws://192.168.1.10:4455/"
        assertEquals("lone high surrogate", null, ObsConnectUri.parse(prefix + hi + "pw"))
        assertEquals("lone low surrogate", null, ObsConnectUri.parse(prefix + lo + "pw"))
        assertEquals("trailing high surrogate", null, ObsConnectUri.parse(prefix + "pw" + hi))
        assertEquals("high surrogate before ascii", null, ObsConnectUri.parse(prefix + "a" + hi + "b"))
        assertEquals("paired surrogates", String(Character.toChars(0x1F600)), ObsConnectUri.parse(prefix + 0xD83D.toChar() + 0xDE00.toChar())?.password)
    }
}
