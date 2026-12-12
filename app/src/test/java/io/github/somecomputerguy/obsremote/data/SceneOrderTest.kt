package io.github.somecomputerguy.obsremote.data
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
class SceneOrderTest {
    @Test fun mergeEmptySavedGivesObsOrder() {
        assertEquals(listOf("A", "B", "C"), mergeSceneOrder(emptyList(), listOf("A", "B", "C")))
    }
    @Test fun mergePreservesSavedSubsetOrder() {
        assertEquals(listOf("C", "A", "B"), mergeSceneOrder(listOf("C", "A"), listOf("A", "B", "C")))
    }
    @Test fun mergeAppendsNewObsScenesInObsOrderNeverResetsOurs() {
        assertEquals(listOf("B", "A", "C", "D"), mergeSceneOrder(listOf("B", "A"), listOf("A", "C", "B", "D")))
    }
    @Test fun mergeDropsRemovedScenes() {
        assertEquals(listOf("A", "C", "B"), mergeSceneOrder(listOf("A", "Gone", "C"), listOf("A", "B", "C")))
        assertEquals(listOf("A", "C"), mergeSceneOrder(listOf("A", "Gone", "C"), listOf("C", "A")))
    }
    @Test fun mergeRenameIsOldDroppedNewAtEnd() {
        assertEquals(listOf("A", "B", "NewName"), mergeSceneOrder(listOf("A", "OldName", "B"), listOf("A", "B", "NewName")))
    }
    @Test fun mergeDedupesSavedFirstWins() {
        assertEquals(listOf("C", "A", "B"), mergeSceneOrder(listOf("C", "A", "C", "A"), listOf("A", "B", "C")))
    }
    @Test fun mergeEmptyObsGivesEmpty() {
        assertEquals(emptyList<String>(), mergeSceneOrder(listOf("A", "B"), emptyList()))
        assertEquals(emptyList<String>(), mergeSceneOrder(emptyList(), emptyList()))
    }
    @Test fun mergeKeepsObsDuplicatesAndHandlesLargeLists() {
        assertEquals(listOf("A", "B", "B"), mergeSceneOrder(listOf("A"), listOf("A", "B", "B")))
        val obs = (1..2000).map { "S$it" }
        assertEquals(listOf("S2000", "S1") + (2..1999).map { "S$it" }, mergeSceneOrder(listOf("S2000", "S1", "Gone"), obs))
    }
    @Test fun codecRoundTripsTrickyNames() {
        val names = listOf("plain", "with spaces", "colon: inside", "line\nbreak", "日本語シーン", "emoji 🎬🔴", "mix: a\nb 🎬", " trailing ", "tab\tname")
        assertEquals(names, decodeSceneOrder(encodeSceneOrder(names)))
        assertEquals(listOf("only one"), decodeSceneOrder(encodeSceneOrder(listOf("only one"))))
    }
    @Test fun codecEmptyAndTolerantDecode() {
        assertEquals("", encodeSceneOrder(emptyList()))
        assertEquals(emptyList<String>(), decodeSceneOrder(null))
        assertEquals(emptyList<String>(), decodeSceneOrder(""))
        assertEquals(emptyList<String>(), decodeSceneOrder("   "))
        assertEquals(emptyList<String>(), decodeSceneOrder("!!!not-base64!!!"))
        assertEquals(listOf("A"), decodeSceneOrder("!!!bad!!!\nQQ=="))
        assertEquals(listOf("A"), decodeSceneOrder("QQ==\n"))
    }
    @Test fun normalizeServerKeyAndSceneOrderKey() {
        assertEquals("ws://192.168.1.10", normalizeServerKey("192.168.1.10:4455"))
        assertEquals("ws://192.168.1.10", normalizeServerKey("ws://192.168.1.10:4455"))
        assertEquals("ws://192.168.1.10", normalizeServerKey("192.168.1.10"))
        assertEquals(normalizeServerKey("192.168.1.10:4455"), normalizeServerKey("ws://192.168.1.10:4455"))
        assertEquals("ws://192.168.1.10", normalizeServerKey("ws://192.168.1.10:4455/"))
        assertEquals("wss://example.com", normalizeServerKey("wss://example.com"))
        assertEquals("wss://example.com", normalizeServerKey("wss://example.com:443"))
        assertEquals(normalizeServerKey("wss://example.com"), normalizeServerKey("wss://example.com:443"))
        assertEquals(normalizeServerKey("wss://example.com"), normalizeServerKey("wss://example.com:443/"))
        assertEquals("wss://example.com", normalizeServerKey("wss://example.com/"))
        assertEquals(normalizeServerKey("wss://example.com"), normalizeServerKey(normalizeServerKey("wss://example.com")))
        assertEquals(normalizeServerKey("wss://example.com:443"), normalizeServerKey(normalizeServerKey("wss://example.com:443")))
        assertEquals("ws://192.168.1.10:1234", normalizeServerKey("ws://192.168.1.10:1234"))
        assertEquals("ws://192.168.1.10:1234", normalizeServerKey("ws://192.168.1.10:1234/"))
        assertEquals("ws://192.168.1.10:1234/foo", normalizeServerKey("ws://192.168.1.10:1234/foo"))
        assertEquals("scene_order:ws://192.168.1.10", sceneOrderKey("192.168.1.10:4455"))
        assertEquals(sceneOrderKey("192.168.1.10:4455"), sceneOrderKey("ws://192.168.1.10:4455"))
        assertEquals(sceneOrderKey("192.168.1.10:4455"), sceneOrderKey("ws://192.168.1.10:4455/"))
        assertEquals("scene_order:wss://example.com", sceneOrderKey("wss://example.com"))
        assertEquals(sceneOrderKey("wss://example.com"), sceneOrderKey("wss://example.com:443/"))
    }
    @Test fun normalizeServerKeyStripsQueryAndUserinfoSecrets() {
        assertEquals("ws://h/ws", normalizeServerKey("ws://h:4455/ws?token=abc"))
        assertEquals(normalizeServerKey("ws://h:4455/ws?token=abc"), normalizeServerKey("ws://h:4455/ws?token=rotated"))
        assertEquals(normalizeServerKey("ws://h:4455/ws"), normalizeServerKey("ws://h:4455/ws?token=abc"))
        assertEquals("ws://h", normalizeServerKey("ws://h:4455?token=abc"))
        assertEquals("ws://h", normalizeServerKey("ws://h:4455/?token=abc"))
        assertEquals("ws://h/ws", normalizeServerKey("ws://user:secret@h:4455/ws?token=abc"))
        assertEquals("scene_order:ws://h/ws", sceneOrderKey("ws://h:4455/ws?token=abc"))
        assertFalse(sceneOrderKey("ws://user:secret@h:4455/ws?token=abc").contains("secret"))
        assertFalse(sceneOrderKey("ws://h:4455/ws?token=abc").contains("token"))
        assertEquals(normalizeServerKey("ws://h:4455/ws?token=abc"), normalizeServerKey(normalizeServerKey("ws://h:4455/ws?token=abc")))
    }
    @Test fun legacyKeyKeepsOldQueryFormForMigration() {
        assertEquals("scene_order:ws://h/ws?token=abc", legacySceneOrderKey("ws://h:4455/ws?token=abc"))
        assertEquals("scene_order:ws://h?token=abc", legacySceneOrderKey("ws://h:4455?token=abc"))
        assertEquals("scene_order:ws://h", legacySceneOrderKey("ws://h:4455"))
        assertEquals("ws://user:secret@h:4455/ws?token=abc", legacyNormalizeServerKey("ws://user:secret@h:4455/ws?token=abc"))
    }
}
