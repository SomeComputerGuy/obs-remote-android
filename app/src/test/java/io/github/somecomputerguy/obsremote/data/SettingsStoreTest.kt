package io.github.somecomputerguy.obsremote.data
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.util.Base64
import javax.crypto.AEADBadTagException
class SettingsStoreTest {
    @Test fun badKeyChain() {
        assertTrue(isBadKeyError(InvalidKeyException("x")))
        assertTrue(isBadKeyError(ProviderException("x", InvalidKeyException("y"))))
        assertTrue(isBadKeyError(ProviderException("x")))
        assertTrue(isBadKeyError(KeyStoreException("x")))
        assertTrue(isBadKeyError(RuntimeException(KeyStoreException("x"))))
        assertTrue(isBadKeyError(RuntimeException(InvalidKeyException("x"))))
        assertFalse(isBadKeyError(IllegalStateException("x")))
        assertFalse(isBadKeyError(RuntimeException("x", IllegalArgumentException())))
    }
    @Test fun transientKeystoreError() {
        assertTrue(isTransientKeystoreError(KeyStoreException("x")))
        assertTrue(isTransientKeystoreError(ProviderException("x")))
        assertTrue(isTransientKeystoreError(RuntimeException(KeyStoreException("x"))))
        assertFalse(isTransientKeystoreError(ProviderException("x", InvalidKeyException("y"))))
        assertFalse(isTransientKeystoreError(AEADBadTagException("x")))
        assertFalse(isTransientKeystoreError(IllegalArgumentException("x")))
        assertFalse(isTransientKeystoreError(IllegalStateException("no keystore key")))
    }
    private class FakePrefs : SettingsPrefs {
        val map = mutableMapOf<String, Any?>()
        val commits = mutableListOf<Boolean>()
        override fun getString(key: String): String? = map[key] as String?; override val all: Map<String, *> get() = map.toMap()
        override fun edit(): SettingsPrefs.Editor = object : SettingsPrefs.Editor {
            private val pending = mutableMapOf<String, Any?>(); private var wipe = false
            override fun putString(key: String, value: String) = apply { pending[key] = value }; override fun putInt(key: String, value: Int) = apply { pending[key] = value }; override fun putLong(key: String, value: Long) = apply { pending[key] = value }; override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }; override fun putFloat(key: String, value: Float) = apply { pending[key] = value }; override fun putStringSet(key: String, value: Set<String>) = apply { pending[key] = value.toSet() }; override fun remove(key: String) = apply { pending[key] = null }; override fun clear() = apply { wipe = true }
            override fun commit(): Boolean { if (wipe) map.clear(); pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }; return commits.removeFirstOrNull() ?: true }
        }
    }
    private class FakeCipher(var badAliases: MutableSet<String> = mutableSetOf()) : PasswordCipher {
        val deleted = mutableListOf<String>()
        val deleteFailures = mutableMapOf<String, Int>()
        override fun encrypt(password: String, alias: String): Pair<String, String> { if (alias in badAliases) throw InvalidKeyException(); return "iv" to Base64.getEncoder().encodeToString("$alias|$password".toByteArray()) }
        override fun decrypt(ivText: String, ctText: String, alias: String): String { val raw = String(Base64.getDecoder().decode(ctText)); if (!raw.startsWith("$alias|")) throw InvalidKeyException(); return raw.removePrefix("$alias|") }
        override fun deleteEntry(alias: String) { val n = deleteFailures[alias] ?: 0; if (n > 0) { deleteFailures[alias] = n - 1; throw KeyStoreException("x") }; deleted += alias; badAliases.remove(alias) }
    }
    private fun store(prefs: FakePrefs, cipher: FakeCipher = FakeCipher()) = SettingsStore(prefs, cipher)
    @Test fun saveLoadRoundTripAndEmptyPassword() {
        val prefs = FakePrefs(); val store = store(prefs); assertTrue(store.save(ConnectionSettings("ws://192.168.1.10:4455", "pw"))); assertEquals(ConnectionSettings("ws://192.168.1.10:4455", "pw"), store.load())
        assertTrue(store.save(ConnectionSettings("ws://192.168.1.10:4455", ""))); assertEquals(ConnectionSettings("ws://192.168.1.10:4455", ""), store.load())
    }
    @Test fun clearRemovesSettingsAndDeletesBothKeys() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher); assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw"))); assertTrue(store.clear())
        assertNull(store.load()); assertTrue(prefs.map.isEmpty()); assertEquals(listOf("obsr_password", "obsr_password_2"), cipher.deleted)
    }
    @Test fun clearKeepsHoldModeAndOtherServersOrderButDeletesSavedServersOrder() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw")))
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("B", "A")))
        assertTrue(store.saveSceneOrder("ws://other:4455", listOf("X", "Y")))
        assertTrue(store.saveHoldMode(false))
        assertTrue(store.clear())
        assertNull(store.load()); assertEquals(listOf("obsr_password", "obsr_password_2"), cipher.deleted)
        assertFalse(prefs.map.containsKey("url")); assertFalse(prefs.map.containsKey("pw_iv")); assertFalse(prefs.map.containsKey("pw_ct")); assertFalse(prefs.map.containsKey("pw_alias"))
        assertFalse(store.hasSceneOrder("ws://h:4455")); assertEquals(emptyList<String>(), store.sceneOrder("ws://h:4455"))
        assertEquals(listOf("X", "Y"), store.sceneOrder("ws://other:4455"))
        assertFalse(store.loadHoldMode())
    }
    @Test fun sceneOrderSaveLoadPerServerIsolatedAndNormalizedEqualUrlsShare() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.saveSceneOrder("192.168.1.10:4455", listOf("B", "A", "emoji 🎬", "with\nnewline")))
        assertEquals(listOf("B", "A", "emoji 🎬", "with\nnewline"), store.sceneOrder("ws://192.168.1.10:4455"))
        assertTrue(store.saveSceneOrder("ws://other:4455", listOf("Z")))
        assertEquals(listOf("Z"), store.sceneOrder("ws://other:4455"))
        assertEquals(listOf("B", "A", "emoji 🎬", "with\nnewline"), store.sceneOrder("192.168.1.10"))
        assertEquals(emptyList<String>(), store.sceneOrder("ws://never-saved:4455"))
    }
    @Test fun hasSceneOrderPresenceIncludingCorruptValue() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertFalse(store.hasSceneOrder("ws://h:4455"))
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("A")))
        assertTrue(store.hasSceneOrder("ws://h:4455"))
        prefs.map["scene_order:ws://h"] = "!!!corrupt!!!"
        assertTrue(store.hasSceneOrder("ws://h:4455")); assertEquals(emptyList<String>(), store.sceneOrder("ws://h:4455"))
        prefs.map["scene_order:ws://h"] = ""; assertTrue(store.hasSceneOrder("ws://h:4455"))
    }
    @Test fun saveSceneOrderEmptyRemovesKeyAndClearSceneOrderOnlyThatServer() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("A"))); assertTrue(store.saveSceneOrder("ws://other:4455", listOf("Z")))
        assertTrue(store.saveSceneOrder("ws://h:4455", emptyList()))
        assertFalse(store.hasSceneOrder("ws://h:4455")); assertFalse(prefs.map.containsKey("scene_order:ws://h"))
        assertEquals(listOf("Z"), store.sceneOrder("ws://other:4455"))
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("A", "B")))
        assertTrue(store.clearSceneOrder("ws://h:4455"))
        assertFalse(store.hasSceneOrder("ws://h:4455")); assertEquals(listOf("Z"), store.sceneOrder("ws://other:4455"))
    }
    @Test fun failedSceneOrderCommitRollsBackPreviousValueAndAbsence() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("Old")))
        prefs.commits += listOf(false, true); assertFalse(store.saveSceneOrder("ws://h:4455", listOf("New")))
        assertEquals(listOf("Old"), store.sceneOrder("ws://h:4455"))
        prefs.commits += listOf(false, false, false, false); assertFalse(store.saveSceneOrder("ws://h:4455", listOf("Newer")))
        val prefs2 = FakePrefs(); val store2 = store(prefs2)
        prefs2.commits += listOf(false, true); assertFalse(store2.saveSceneOrder("ws://h:4455", listOf("A")))
        assertFalse(store2.hasSceneOrder("ws://h:4455"))
        prefs2.commits += listOf(false, true); assertFalse(store2.clearSceneOrder("ws://h:4455"))
        assertFalse(store2.hasSceneOrder("ws://h:4455"))
        assertTrue(store2.saveSceneOrder("ws://h:4455", listOf("A")))
        prefs2.commits += listOf(false, true); assertFalse(store2.clearSceneOrder("ws://h:4455"))
        assertEquals(listOf("A"), store2.sceneOrder("ws://h:4455"))
    }
    @Test fun keepScreenOnDefaultTrueRoundTripAndRollback() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.loadKeepScreenOn())
        assertTrue(store.saveKeepScreenOn(false)); assertFalse(store.loadKeepScreenOn()); assertEquals("false", prefs.map["keep_screen_on"])
        assertTrue(store.saveKeepScreenOn(true)); assertTrue(store.loadKeepScreenOn())
        prefs.commits += listOf(false, true); assertFalse(store.saveKeepScreenOn(false)); assertTrue(store.loadKeepScreenOn())
        prefs.map["keep_screen_on"] = "garbage"; assertTrue(store.loadKeepScreenOn())
    }
    @Test fun holdModeDefaultTrueRoundTripAndRollback() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.loadHoldMode())
        assertTrue(store.saveHoldMode(false)); assertFalse(store.loadHoldMode()); assertEquals("false", prefs.map["hold_mode_enabled"])
        assertTrue(store.saveHoldMode(true)); assertTrue(store.loadHoldMode()); assertEquals("true", prefs.map["hold_mode_enabled"])
        prefs.commits += listOf(false, true); assertFalse(store.saveHoldMode(false)); assertTrue(store.loadHoldMode())
        prefs.map["hold_mode_enabled"] = "garbage"; assertTrue(store.loadHoldMode())
        prefs.map["hold_mode_enabled"] = 1; assertTrue(store.loadHoldMode())
    }
    @Test fun parseHoldDelayMsCases() {
        assertNull(parseHoldDelayMs("")); assertNull(parseHoldDelayMs("   ")); assertNull(parseHoldDelayMs("-1"))
        assertNull(parseHoldDelayMs("1001")); assertNull(parseHoldDelayMs("abc")); assertNull(parseHoldDelayMs("12a"))
        assertNull(parseHoldDelayMs("99999999999999999999")); assertNull(parseHoldDelayMs("+5")); assertNull(parseHoldDelayMs("1.5"))
        assertEquals(0, parseHoldDelayMs("0")); assertEquals(500, parseHoldDelayMs("500")); assertEquals(1000, parseHoldDelayMs("1000"))
        assertEquals(250, parseHoldDelayMs(" 250 ")); assertEquals(7, parseHoldDelayMs("007"))
    }
    @Test fun holdDelayDefault500RoundTripCorruptAndRollback() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertEquals(500, store.loadHoldDelayMs())
        assertTrue(store.saveHoldDelayMs(0)); assertEquals(0, store.loadHoldDelayMs()); assertEquals("0", prefs.map["hold_delay_ms"])
        assertTrue(store.saveHoldDelayMs(1000)); assertEquals(1000, store.loadHoldDelayMs())
        prefs.commits += listOf(false, true); assertFalse(store.saveHoldDelayMs(250)); assertEquals(1000, store.loadHoldDelayMs())
        prefs.map["hold_delay_ms"] = "garbage"; assertEquals(500, store.loadHoldDelayMs())
        prefs.map["hold_delay_ms"] = "1001"; assertEquals(500, store.loadHoldDelayMs())
        prefs.map["hold_delay_ms"] = 1; assertEquals(500, store.loadHoldDelayMs())
    }
    @Test fun parsePreviewIntervalMsCases() {
        assertNull(parsePreviewIntervalMs("")); assertNull(parsePreviewIntervalMs("99"))
        assertEquals(100, parsePreviewIntervalMs("100")); assertEquals(5000, parsePreviewIntervalMs("5000"))
        assertNull(parsePreviewIntervalMs("5001")); assertNull(parsePreviewIntervalMs("abc"))
        assertEquals(250, parsePreviewIntervalMs(" 250 "))
    }
    @Test fun previewDefaultsOnAnd1000WhenUnsetOrCorrupt() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.loadPreviewEnabled()); assertEquals(1000, store.loadPreviewIntervalMs())
        prefs.map["preview_enabled"] = "garbage"; assertTrue(store.loadPreviewEnabled())
        prefs.map["preview_enabled"] = 1; assertTrue(store.loadPreviewEnabled())
        prefs.map["preview_interval_ms"] = "garbage"; assertEquals(1000, store.loadPreviewIntervalMs())
        prefs.map["preview_interval_ms"] = "99"; assertEquals(1000, store.loadPreviewIntervalMs())
        prefs.map["preview_interval_ms"] = 250; assertEquals(1000, store.loadPreviewIntervalMs())
    }
    @Test fun previewRoundTripAndRollback() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.savePreviewEnabled(false)); assertFalse(store.loadPreviewEnabled()); assertEquals("false", prefs.map["preview_enabled"])
        assertTrue(store.savePreviewEnabled(true)); assertTrue(store.loadPreviewEnabled())
        prefs.commits += listOf(false, true); assertFalse(store.savePreviewEnabled(false)); assertTrue(store.loadPreviewEnabled())
        assertTrue(store.savePreviewIntervalMs(250)); assertEquals(250, store.loadPreviewIntervalMs()); assertEquals("250", prefs.map["preview_interval_ms"])
        prefs.commits += listOf(false, true); assertFalse(store.savePreviewIntervalMs(500)); assertEquals(250, store.loadPreviewIntervalMs())
    }
    @Test fun sceneOrderToleratesNonStringStoredValue() {
        val prefs = FakePrefs(); val store = store(prefs); prefs.map["scene_order:ws://h"] = 42
        assertEquals(emptyList<String>(), store.sceneOrder("ws://h:4455")); assertFalse(store.hasSceneOrder("ws://h:4455"))
    }
    @Test fun saveRotatesAliasWhenCurrentKeyIsBad() {
        val prefs = FakePrefs(); val cipher = FakeCipher(mutableSetOf("obsr_password")); val store = store(prefs, cipher); assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw")))
        assertEquals("obsr_password_2", prefs.map["pw_alias"]); assertEquals(listOf("obsr_password"), cipher.deleted); assertEquals("pw", store.load()?.password)
    }
    @Test fun saveDeletesAndRecreatesAliasWhenBothKeysBad() {
        val prefs = FakePrefs(); val cipher = FakeCipher(mutableSetOf("obsr_password", "obsr_password_2")); val store = store(prefs, cipher); assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw")))
        assertEquals(listOf("obsr_password_2", "obsr_password"), cipher.deleted); assertEquals("pw", store.load()?.password)
    }
    @Test fun saveDoesNotDeleteAlternateKeyHoldingCiphertextWhenAliasMissing() {
        val prefs = FakePrefs(); val cipher = FakeCipher(mutableSetOf("obsr_password", "obsr_password_2")); val store = store(prefs, cipher)
        val ct = Base64.getEncoder().encodeToString("obsr_password_2|oldpw".toByteArray())
        prefs.map["url"] = "ws://h:4455"; prefs.map["pw_iv"] = "iv"; prefs.map["pw_ct"] = ct
        assertFalse(store.save(ConnectionSettings("ws://h:4455", "newpw")))
        assertTrue(cipher.deleted.isEmpty()); assertEquals(ct, prefs.map["pw_ct"]); assertFalse(prefs.map.containsKey("pw_alias"))
        prefs.map["pw_alias"] = "obsr_password_2"; assertEquals("oldpw", store.load()?.password)
    }
    @Test fun failedSaveRollsBackAndFailedRollbackStillReportsFailure() {
        val prefs = FakePrefs(); val store = store(prefs); val old = ConnectionSettings("ws://old:4455", "oldpw"); assertTrue(store.save(old))
        prefs.commits += listOf(false, true); assertFalse(store.save(ConnectionSettings("ws://new:4455", "newpw"))); assertEquals(old, store.load())
        prefs.commits += listOf(false, false, false, false); assertFalse(store.save(ConnectionSettings("ws://new:4455", "newpw"))); assertEquals(old, store.load())
    }
    @Test fun failedClearRollsBackAndFailedRollbackStillReportsFailure() {
        val prefs = FakePrefs(); val store = store(prefs); val old = ConnectionSettings("ws://old:4455", "oldpw"); assertTrue(store.save(old))
        prefs.commits += listOf(false, true); assertFalse(store.clear()); assertEquals(old, store.load())
        prefs.commits += listOf(false, false, false, false); assertFalse(store.clear()); assertEquals(old, store.load())
    }
    @Test fun clearWithExtraDraftUrlRemovesSavedAndDraftOrdersKeepsOthers() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw")))
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("B", "A")))
        assertTrue(store.saveSceneOrder("ws://draft:4455", listOf("D2", "D1")))
        assertTrue(store.saveSceneOrder("ws://other:4455", listOf("X", "Y")))
        assertTrue(store.saveHoldMode(false))
        assertTrue(store.clear("ws://draft:4455"))
        assertNull(store.load()); assertEquals(listOf("obsr_password", "obsr_password_2"), cipher.deleted)
        assertFalse(store.hasSceneOrder("ws://h:4455")); assertFalse(store.hasSceneOrder("ws://draft:4455"))
        assertEquals(listOf("X", "Y"), store.sceneOrder("ws://other:4455")); assertFalse(store.loadHoldMode())
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw"))); assertTrue(store.saveSceneOrder("ws://h:4455", listOf("A")))
        assertTrue(store.clear("h:4455")); assertNull(store.load()); assertFalse(store.hasSceneOrder("ws://h:4455"))
    }
    @Test fun failedClearWithExtraDraftUrlRollsBackCredentialsAndBothOrders() {
        val prefs = FakePrefs(); val store = store(prefs)
        val old = ConnectionSettings("ws://h:4455", "pw"); assertTrue(store.save(old))
        assertTrue(store.saveSceneOrder("ws://h:4455", listOf("B", "A"))); assertTrue(store.saveSceneOrder("ws://draft:4455", listOf("D")))
        prefs.commits += listOf(false, true); assertFalse(store.clear("ws://draft:4455"))
        assertEquals(old, store.load()); assertEquals(listOf("B", "A"), store.sceneOrder("ws://h:4455")); assertEquals(listOf("D"), store.sceneOrder("ws://draft:4455"))
        prefs.commits += listOf(false, false, false, false); assertFalse(store.clear("ws://draft:4455"))
        assertEquals(old, store.load()); assertEquals(listOf("B", "A"), store.sceneOrder("ws://h:4455")); assertEquals(listOf("D"), store.sceneOrder("ws://draft:4455"))
    }
    @Test fun emptyPasswordSaveDeletesStoredKeyAndDeleteFailureRollsBack() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw"))); assertTrue(store.save(ConnectionSettings("ws://h:4455", "")))
        assertEquals(listOf("obsr_password"), cipher.deleted)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw"))); cipher.deleteFailures["obsr_password"] = 99
        assertFalse(store.save(ConnectionSettings("ws://h:4455", ""))); assertEquals("pw", store.load()?.password)
    }
    @Test fun clearIgnoresKeyDeleteFailureAfterWipeButRotationFailureRollsBackSave() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw"))); cipher.deleteFailures["obsr_password_2"] = 99; assertTrue(store.clear()); assertNull(store.load()); assertTrue(prefs.map.isEmpty()); assertEquals(listOf("obsr_password"), cipher.deleted)
        val prefs2 = FakePrefs(); val cipher2 = FakeCipher(mutableSetOf("obsr_password")); val store2 = store(prefs2, cipher2)
        cipher2.deleteFailures["obsr_password"] = 99; assertFalse(store2.save(ConnectionSettings("ws://h:4455", "pw"))); assertNull(store2.load())
    }
    @Test fun loadWithNonStringUrlOrPartialCiphertextIsUnreadable() {
        val prefs = FakePrefs(); prefs.map["url"] = 4455; assertEquals(ConnectionSettings("", "", true), store(prefs).load())
        prefs.map["url"] = "ws://h:4455"; prefs.map["pw_iv"] = "iv"; assertEquals(ConnectionSettings("ws://h:4455", "", true), store(prefs).load())
        val prefs2 = FakePrefs(); val store2 = store(prefs2); assertTrue(store2.save(ConnectionSettings("ws://h:4455", "pw"))); prefs2.map["pw_ct"] = "AAAA"; assertEquals(ConnectionSettings("ws://h:4455", "", true), store2.load())
    }
    @Test fun unreadableRollbackDoesNotPairAuthoritativeUrlWithDraftPassword() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://a:4455", "pw-a")))
        prefs.map["pw_ct"] = "AAAA"
        val authoritative = store.load(); assertEquals(ConnectionSettings("ws://a:4455", "", true), authoritative)
        assertTrue(store.save(ConnectionSettings("ws://b:4455", "pw-b")))
        assertTrue(store.save(authoritative!!))
        assertEquals(ConnectionSettings("ws://a:4455", ""), store.load())
        assertFalse(prefs.map.containsKey("pw_iv")); assertFalse(prefs.map.containsKey("pw_ct")); assertFalse(prefs.map.containsKey("pw_alias"))
        assertTrue("obsr_password" in cipher.deleted)
        val prefs2 = FakePrefs(); val store2 = store(prefs2)
        assertTrue(store2.save(ConnectionSettings("ws://b:4455", "")))
        assertTrue(store2.save(ConnectionSettings("ws://a:4455", "", true)))
        assertEquals(ConnectionSettings("ws://a:4455", ""), store2.load())
    }
    @Test fun unreadableEmptySaveFailureRestoresCompletePreviousRecord() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        val draft = ConnectionSettings("ws://b:4455", "pw-b"); assertTrue(store.save(draft))
        val authoritative = ConnectionSettings("ws://a:4455", "", true)
        prefs.commits += listOf(false, true); assertFalse(store.save(authoritative)); assertEquals(draft, store.load())
        cipher.deleteFailures["obsr_password"] = 99
        assertFalse(store.save(authoritative)); assertEquals(draft, store.load())
    }
    @Test fun clearWithNonStringUrlSucceedsAndRemovesCredentials() {
        val prefs = FakePrefs(); val cipher = FakeCipher(); val store = store(prefs, cipher)
        assertTrue(store.save(ConnectionSettings("ws://h:4455", "pw")))
        assertTrue(store.saveSceneOrder("ws://other:4455", listOf("X", "Y")))
        prefs.map["url"] = 4455
        assertEquals(ConnectionSettings("", "", true), store.load())
        assertTrue(store.clear())
        assertNull(store.load()); assertFalse(prefs.map.containsKey("url")); assertFalse(prefs.map.containsKey("pw_iv")); assertFalse(prefs.map.containsKey("pw_ct")); assertFalse(prefs.map.containsKey("pw_alias"))
        assertEquals(listOf("obsr_password", "obsr_password_2"), cipher.deleted)
        assertEquals(listOf("X", "Y"), store.sceneOrder("ws://other:4455"))
    }
    @Test fun singleKeyWriteRepairsNonStringValueAndFailedWriteRestoresItTyped() {
        val prefs = FakePrefs(); val store = store(prefs)
        prefs.map["hold_mode_enabled"] = 1; assertTrue(store.saveHoldMode(false)); assertFalse(store.loadHoldMode()); assertEquals("false", prefs.map["hold_mode_enabled"])
        prefs.map["hold_delay_ms"] = 42L; assertTrue(store.saveHoldDelayMs(250)); assertEquals(250, store.loadHoldDelayMs())
        prefs.map["scene_order:ws://h"] = 42; assertTrue(store.saveSceneOrder("ws://h:4455", listOf("A"))); assertEquals(listOf("A"), store.sceneOrder("ws://h:4455"))
        prefs.map["scene_order:ws://h"] = true; assertTrue(store.clearSceneOrder("ws://h:4455")); assertFalse(prefs.map.containsKey("scene_order:ws://h"))
        prefs.map["hold_mode_enabled"] = 7; prefs.commits += listOf(false, true); assertFalse(store.saveHoldMode(true)); assertEquals(7, prefs.map["hold_mode_enabled"])
    }
    @Test fun failedSaveAndClearRollbackPreserveNonStringValues() {
        val prefs = FakePrefs(); val store = store(prefs); val old = ConnectionSettings("ws://old:4455", "oldpw"); assertTrue(store.save(old))
        prefs.map["pw_iv"] = 123; prefs.map["hold_mode_enabled"] = 1
        prefs.commits += listOf(false, true); assertFalse(store.save(ConnectionSettings("ws://new:4455", "newpw")))
        assertEquals(123, prefs.map["pw_iv"]); assertEquals("ws://old:4455", prefs.map["url"]); assertEquals("obsr_password", prefs.map["pw_alias"])
        prefs.commits += listOf(false, true); assertFalse(store.clear())
        assertEquals(123, prefs.map["pw_iv"]); assertEquals(1, prefs.map["hold_mode_enabled"]); assertEquals("ws://old:4455", prefs.map["url"])
        prefs.map["pw_iv"] = "iv"; assertEquals(old, store.load())
    }
    @Test fun loadProbesAlternateAliasWhenPwAliasMissingOrInvalid() {
        val prefs = FakePrefs(); val store = store(prefs)
        prefs.map["url"] = "ws://h:4455"; prefs.map["pw_iv"] = "iv"; prefs.map["pw_ct"] = Base64.getEncoder().encodeToString("obsr_password_2|oldpw".toByteArray())
        assertEquals(ConnectionSettings("ws://h:4455", "oldpw"), store.load())
        prefs.map["pw_alias"] = "garbage"; assertEquals("oldpw", store.load()?.password)
        prefs.map["pw_ct"] = Base64.getEncoder().encodeToString("obsr_password|primary".toByteArray()); prefs.map.remove("pw_alias")
        assertEquals("primary", store.load()?.password)
        prefs.map["pw_alias"] = 9; assertEquals("primary", store.load()?.password)
    }
    @Test fun sceneOrderMigratesLegacyQueryKeyFromSameUrl() {
        val prefs = FakePrefs(); val store = store(prefs)
        prefs.map["scene_order:ws://h/ws?token=old"] = encodeSceneOrder(listOf("B", "A"))
        assertEquals(listOf("B", "A"), store.sceneOrder("ws://h:4455/ws?token=old"))
        assertEquals(encodeSceneOrder(listOf("B", "A")), prefs.map["scene_order:ws://h/ws"])
        assertFalse(prefs.map.containsKey("scene_order:ws://h/ws?token=old"))
        assertTrue(store.hasSceneOrder("ws://h:4455/ws?token=whatever"))
    }
    @Test fun sceneOrderMigratesLegacyKeyAfterTokenRotation() {
        val prefs = FakePrefs(); val store = store(prefs)
        prefs.map["scene_order:ws://h/ws?token=old"] = encodeSceneOrder(listOf("C"))
        assertTrue(store.hasSceneOrder("ws://h:4455/ws?token=new"))
        assertEquals(listOf("C"), store.sceneOrder("ws://h:4455/ws?token=new"))
        assertEquals(encodeSceneOrder(listOf("C")), prefs.map["scene_order:ws://h/ws"])
        assertFalse(prefs.map.containsKey("scene_order:ws://h/ws?token=old"))
    }
    @Test fun sceneOrderSaveWithQueryUrlIsSecretFreeAndClearRemovesLegacyVariants() {
        val prefs = FakePrefs(); val store = store(prefs)
        assertTrue(store.saveSceneOrder("ws://h:4455/ws?token=abc", listOf("B", "A")))
        assertTrue(prefs.map.keys.none { it.contains("token") || it.contains("abc") })
        assertEquals(listOf("B", "A"), store.sceneOrder("ws://h:4455/ws?token=rotated"))
        assertEquals(listOf("B", "A"), store.sceneOrder("ws://h:4455/ws"))
        prefs.map["scene_order:ws://h/ws?token=legacy"] = encodeSceneOrder(listOf("L"))
        assertTrue(store.clearSceneOrder("ws://h:4455/ws?token=whatever"))
        assertFalse(store.hasSceneOrder("ws://h:4455/ws"))
        assertTrue(prefs.map.keys.none { it.startsWith("scene_order:") })
        prefs.map["scene_order:ws://h/ws?token=legacy2"] = encodeSceneOrder(listOf("L2"))
        assertTrue(store.save(ConnectionSettings("ws://h:4455/ws?token=t1", "pw")))
        assertTrue(store.clear())
        assertTrue(prefs.map.keys.none { it.startsWith("scene_order:") })
    }
}
