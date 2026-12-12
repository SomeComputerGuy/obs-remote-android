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
}
