package io.github.somecomputerguy.obsremote.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConnectionSettingsTest {
    @Test fun toStringRedactsUserinfoQueryFragmentAndPath() {
        val s = ConnectionSettings("ws://user:secret@obs.example.com:4455/ws?token=abc#frag", "hunter2").toString()
        assertEquals("ConnectionSettings(url=ws://obs.example.com:4455, password=***, passwordUnreadable=false)", s)
        assertFalse(s.contains("secret")); assertFalse(s.contains("token")); assertFalse(s.contains("hunter2")); assertFalse(s.contains("/ws"))
    }
    @Test fun toStringKeepsIpv6HostAndPortOnly() {
        assertEquals("ConnectionSettings(url=wss://[fd00::1]:8443, password=***, passwordUnreadable=false)", ConnectionSettings("wss://[fd00::1]:8443/ws?x=1", "pw").toString())
    }
    @Test fun toStringHidesSchemelessUrl() {
        assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=true)", ConnectionSettings("obs.example.com:4455?token=abc", "pw", true).toString())
    }
    @Test fun toStringHidesCredentialBeforeSchemeSeparator() {
        val a = ConnectionSettings("user:secret://obs.example.com:4455", "pw").toString()
        assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", a)
        assertFalse(a.contains("secret")); assertFalse(a.contains("user"))
        val b = ConnectionSettings("host?token=abc://x", "pw").toString()
        assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", b)
        assertFalse(b.contains("token"))
    }
    @Test fun toStringHidesUserinfoWithoutAtDelimiter() {
        for (u in listOf("ws://user:secret/pathsecret", "ws://user:secret?token=abc", "ws://user:secret#fragsecret")) {
            val s = ConnectionSettings(u, "pw").toString()
            assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", s)
            assertFalse(s.contains("secret")); assertFalse(s.contains("token"))
        }
        assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", ConnectionSettings("ws://obs.example.com:٤٤٥٥", "pw").toString())
    }
    @Test fun toStringHidesMappedDelimiterSecrets() {
        for (u in listOf("ws://secret＠obs.example.com:4455", "ws://secret／obs.example.com", "ws://obs.example.com：4455")) {
            val s = ConnectionSettings(u, "pw").toString()
            assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", s)
            assertFalse(s.contains("secret"))
        }
    }
    @Test fun toStringStripsNumericUserinfoAndShowsValidatedHostPort() {
        val shown = "ConnectionSettings(url=ws://host:4455, password=***, passwordUnreadable=false)"
        for (u in listOf("ws://secret:1234@host", "ws://1234@host", "ws://user:pass@host:4455", "ws://host:4455")) {
            val s = ConnectionSettings(u, "pw").toString()
            assertEquals(shown, s); assertFalse(s.contains("secret")); assertFalse(s.contains("1234")); assertFalse(s.contains("user"))
        }
        val v6 = ConnectionSettings("ws://user:pass@[fd00::1]:4455", "pw").toString(); assertEquals("ConnectionSettings(url=ws://[fd00::1]:4455, password=***, passwordUnreadable=false)", v6); assertFalse(v6.contains("user"))
        assertEquals("ConnectionSettings(url=wss://[fd00::1]:8443, password=***, passwordUnreadable=false)", ConnectionSettings("wss://[fd00::1]:8443", "pw").toString())
    }
    @Test fun toStringStopsAuthorityAtSemicolon() {
        val s = ConnectionSettings("ws://good.example.com;secret", "pw").toString()
        assertEquals("ConnectionSettings(url=ws://good.example.com:4455, password=***, passwordUnreadable=false)", s)
        assertFalse(s.contains("secret")); assertFalse(s.contains(';'))
        assertFalse(ConnectionSettings("ws://good.example.com:4455;secret", "pw").toString().contains("secret"))
    }
    @Test fun toStringStripsBackslashQueryFragmentAfterAuthority() {
        val shown = "ConnectionSettings(url=ws://obs.example.com:4455, password=***, passwordUnreadable=false)"
        val a = ConnectionSettings("ws://obs.example.com\\secretpath", "pw").toString()
        assertEquals(shown, a); assertFalse(a.contains("secretpath")); assertFalse(a.contains('\\'))
        assertEquals(shown, ConnectionSettings("ws://obs.example.com:4455?token=abc", "pw").toString())
        assertEquals(shown, ConnectionSettings("ws://obs.example.com:4455#fragsecret", "pw").toString())
        for (u in listOf("ws://?token=abc", "ws:///pathsecret", "ws://#fragsecret", "ws://")) {
            val s = ConnectionSettings(u, "pw").toString()
            assertEquals("ConnectionSettings(url=***, password=***, passwordUnreadable=false)", s)
            assertFalse(s.contains("secret")); assertFalse(s.contains("token"))
        }
    }
}
