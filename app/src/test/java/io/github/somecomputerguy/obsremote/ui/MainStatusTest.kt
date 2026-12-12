package io.github.somecomputerguy.obsremote.ui

import io.github.somecomputerguy.obsremote.obs.ConnectionState
import org.junit.Assert.assertEquals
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
    ) = mainStatusTexts(conn, should, target, loaded, stale)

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

    @Test fun failedAuthHasNoBanner() {
        val t = texts(ConnectionState.Failed("Wrong password", true), should = true)
        assertEquals(StatusKind.CantConnect, t.status)
        assertEquals(BannerKind.None, t.banner)
        assertNull(t.bannerDetail)
        assertEquals(PlaceholderKind.Empty, t.empty)
        assertEquals(PlaceholderKind.Empty, t.preview)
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
        // No target: no user banner either.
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
}
