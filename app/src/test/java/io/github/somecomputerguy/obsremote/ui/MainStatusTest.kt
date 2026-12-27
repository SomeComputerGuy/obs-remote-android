package io.github.somecomputerguy.obsremote.ui

import io.github.somecomputerguy.obsremote.obs.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainStatusTest {
    private fun texts(
        conn: ConnectionState,
        should: Boolean = false,
        target: Boolean = true,
        loaded: Boolean = true,
        stale: Boolean = false,
        unreadable: Boolean = false,
    ) = mainStatusTexts(conn, should, target, loaded, stale, unreadable)

    @Test fun keepScreenOnOnlyWhenSettingOnAndConnected() {
        assertTrue(shouldKeepScreenOn(true, ConnectionState.Connected))
        for (c in listOf(ConnectionState.Disconnected, ConnectionState.Connecting, ConnectionState.Failed("x", false), ConnectionState.Failed("x", true))) {
            assertEquals(false, shouldKeepScreenOn(true, c))
        }
        assertEquals(false, shouldKeepScreenOn(false, ConnectionState.Connected))
    }

    @Test fun connectingIsShortStatusOnly() {
        val t = texts(ConnectionState.Connecting, should = true, loaded = false)
        assertEquals(StatusKind.Connecting, t.status)
        assertEquals(BannerKind.None, t.banner)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
    }

    @Test fun failedDetailOnlyInBannerNotStatus() {
        val t = texts(ConnectionState.Failed("refused", false), should = true)
        assertEquals(StatusKind.CantConnect, t.status)
        assertEquals(BannerKind.FailedDetail, t.banner)
        assertEquals("refused", t.bannerDetail)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
    }

    @Test fun failedAuthShowsDetailInBanner() {
        val t = texts(ConnectionState.Failed("Wrong password", true), should = true)
        assertEquals(StatusKind.CantConnect, t.status)
        assertEquals(BannerKind.FailedDetail, t.banner)
        assertEquals("Wrong password", t.bannerDetail)
        assertTrue(!t.passwordUnreadableBanner)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
    }

    @Test fun passwordAuthFailureBannerHasNoRetry() {
        // Retry with same credentials would fail again; no retry for password auth errors.
        for (msg in listOf("Wrong password", "Password required")) {
            val t = texts(ConnectionState.Failed(msg, true), should = true)
            assertEquals(BannerKind.FailedDetail, t.banner)
            assertEquals(msg, t.bannerDetail)
            assertTrue(!t.bannerRetry)
        }
        // Kicked (authFailed but not a password error) and unreachable keep Retry.
        assertTrue(texts(ConnectionState.Failed("OBS ended this session (kicked). Tap Retry to connect again.", true), should = true).bannerRetry)
        assertTrue(texts(ConnectionState.Failed("Can't connect: refused", false), should = true).bannerRetry)
        assertTrue(texts(ConnectionState.Failed("Timed out connecting to h:4455", false), should = true).bannerRetry)
        assertTrue(texts(ConnectionState.Disconnected, should = true).bannerRetry)
        assertTrue(!texts(ConnectionState.Connecting, should = true).bannerRetry)
        assertTrue(!texts(ConnectionState.Connected, should = true).bannerRetry)
    }

    @Test fun unreadablePasswordReplacesConnectBanner() {
        val t = texts(ConnectionState.Disconnected, should = false, unreadable = true)
        assertTrue(t.passwordUnreadableBanner)
        assertTrue(!t.userDisconnected)
        assertEquals(BannerKind.None, t.banner)
        // Suppresses wanted-reconnect banner, whose Retry would be a silent no-op.
        assertTrue(texts(ConnectionState.Disconnected, should = true, unreadable = true).passwordUnreadableBanner)
        assertEquals(BannerKind.None, texts(ConnectionState.Disconnected, should = true, unreadable = true).banner)
        assertTrue(!texts(ConnectionState.Connected, should = true, unreadable = true).passwordUnreadableBanner)
        assertTrue(!texts(ConnectionState.Disconnected, should = false).passwordUnreadableBanner)
    }

    @Test fun disconnectedWantedIsReconnectingNotBannerText() {
        val t = texts(ConnectionState.Disconnected, should = true)
        assertEquals(StatusKind.Reconnecting, t.status)
        assertEquals(BannerKind.NotConnected, t.banner)
        assertNull(t.bannerDetail)
        assertTrue(!t.userDisconnected)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
    }

    @Test fun disconnectedUnwantedIsNotConnectedTopOnly() {
        val t = texts(ConnectionState.Disconnected, should = false, target = true)
        assertEquals(StatusKind.NotConnected, t.status)
        assertEquals(BannerKind.None, t.banner)
        assertTrue(t.userDisconnected)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
        assertTrue(!texts(ConnectionState.Disconnected, target = false).userDisconnected)
    }

    @Test fun connectedLoadingOnlyInListPane() {
        val t = texts(ConnectionState.Connected, should = true, loaded = false, stale = true)
        assertEquals(StatusKind.Connected, t.status)
        assertEquals(BannerKind.None, t.banner)
        assertEquals(PlaceholderKind.LoadingScenes, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
    }

    @Test fun connectedLoadedPlaceholdersDiffer() {
        val fresh = texts(ConnectionState.Connected, should = true)
        assertEquals(PlaceholderKind.NoScenes, fresh.empty)
        assertEquals(PlaceholderKind.Empty, fresh.preview)
        val stale = texts(ConnectionState.Connected, should = true, stale = true)
        assertEquals(PlaceholderKind.NoScenes, stale.empty)
        assertEquals(PlaceholderKind.NoPreview, stale.preview)
    }

    @Test fun noPlaceholderRepeatsStatusOrBannerWhenOffline() {
        val conns = listOf<ConnectionState>(
            ConnectionState.Connecting,
            ConnectionState.Disconnected,
            ConnectionState.Failed("x", false),
            ConnectionState.Failed("x", true),
        )
        for (c in conns) for (should in listOf(true, false)) for (stale in listOf(true, false)) {
            val t = texts(c, should = should, loaded = false, stale = stale)
            assertEquals(PlaceholderKind.Empty, t.empty)
            assertEquals(PlaceholderKind.Empty, t.preview)
        }
    }

    @Test
    fun localNetworkBannerOnlyWhenUnreachableAndDenied() {
        val failed = ConnectionState.Failed("timeout", false)
        assertTrue(localNetworkBlocked(failed, 37) { false })
        assertFalse(localNetworkBlocked(failed, 37) { true })
        assertFalse(localNetworkBlocked(failed, 36) { false })
        assertFalse(localNetworkBlocked(ConnectionState.Failed("auth", true), 37) { false })
        assertFalse(localNetworkBlocked(ConnectionState.Connecting, 37) { false })
    }
}
