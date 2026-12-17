package io.github.somecomputerguy.obsremote.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SettingsStore internal constructor(private val prefs: SettingsPrefs, private val cipher: PasswordCipher) {
    constructor(context: Context) : this(AndroidSettingsPrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)), AndroidPasswordCipher)

    fun load(): ConnectionSettings? {
        var url: String? = null
        return try {
            val u = prefs.getString(KEY_URL)?.also { url = it } ?: return null
            val ivText = prefs.getString(KEY_PW_IV)
            val ctText = prefs.getString(KEY_PW_CT)
            if (ivText == null && ctText == null) {
                ConnectionSettings(u, "")
            } else if (ivText == null || ctText == null) {
                ConnectionSettings(u, "", passwordUnreadable = true)
            } else {
                val storedAlias = prefsString(KEY_PW_ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT }
                val aliases = if (storedAlias != null) listOf(storedAlias) else listOf(ALIAS, ALIAS_ALT)
                val password = aliases.firstNotNullOfOrNull { alias ->
                    try {
                        cipher.decrypt(ivText, ctText, alias)
                    } catch (e: Exception) {
                        if (!isTransientKeystoreError(e)) null else try { cipher.decrypt(ivText, ctText, alias) } catch (e2: Exception) { null }
                    }
                }
                if (password != null) ConnectionSettings(u, password) else ConnectionSettings(u, "", passwordUnreadable = true)
            }
        } catch (e: Exception) {
            ConnectionSettings(url ?: "", "", passwordUnreadable = true)
        }
    }

    fun save(settings: ConnectionSettings): Boolean {
        var before: Map<String, *>? = null
        val committed = try {
            before = prefs.all
            val editor = prefs.edit().putString(KEY_URL, settings.url)
            if (settings.password.isEmpty()) {
                val storedAlias = prefsString(KEY_PW_ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT } ?: ALIAS
                editor.remove(KEY_PW_IV).remove(KEY_PW_CT).remove(KEY_PW_ALIAS).commit() && deleteKey(storedAlias)
            } else {
                val currentAlias = prefsString(KEY_PW_ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT } ?: ALIAS
                var result: Pair<String, Pair<String, String>>? = null
                try {
                    result = currentAlias to cipher.encrypt(settings.password, currentAlias)
                } catch (e: Exception) {
                    if (!isBadKeyError(e)) return false
                    val newAlias = if (currentAlias == ALIAS) ALIAS_ALT else ALIAS
                    result = try {
                        newAlias to cipher.encrypt(settings.password, newAlias)
                    } catch (e: Exception) {
                        if (!isBadKeyError(e)) return false
                        val storedAlias = prefsString(KEY_PW_ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT }
                        if (storedAlias != currentAlias && (prefsString(KEY_PW_CT) != null || prefsString(KEY_PW_IV) != null)) return false
                        try { cipher.deleteEntry(newAlias) } catch (e: Exception) { return false }
                        try { newAlias to cipher.encrypt(settings.password, newAlias) } catch (e: Exception) { return false }
                    }
                }
                val finalResult = result ?: return false
                val written = editor
                    .putString(KEY_PW_ALIAS, finalResult.first)
                    .putString(KEY_PW_IV, finalResult.second.first)
                    .putString(KEY_PW_CT, finalResult.second.second)
                    .commit()
                if (written && finalResult.first != currentAlias && !deleteKey(currentAlias)) false else written
            }
        } catch (e: Exception) {
            false
        }
        val snapshot = before
        val restored = if (committed || snapshot == null) true else restoreWithRetry { restoreSnapshot(snapshot) }
        return committed && restored
    }

    fun clear(extraSceneOrderUrl: String? = null): Boolean {
        var before: Map<String, *>? = null
        val committed = try {
            before = prefs.all
            val savedUrl = try { prefs.getString(KEY_URL) } catch (e: Exception) { null }
            val editor = prefs.edit().remove(KEY_URL).remove(KEY_PW_IV).remove(KEY_PW_CT).remove(KEY_PW_ALIAS)
            for (target in listOfNotNull(savedUrl, extraSceneOrderUrl)) {
                editor.remove(sceneOrderKey(target)); editor.remove(legacySceneOrderKey(target))
                for (k in legacySceneOrderKeys(target)) editor.remove(k)
            }
            editor.commit()
        } catch (e: Exception) {
            false
        }
        if (committed) {
            // A leftover key is reused by the next save.
            deleteKey(ALIAS); deleteKey(ALIAS_ALT); return true
        }
        val restored = before?.let { restoreWithRetry { restoreAll(it) } } ?: false
        return committed && restored
    }

    fun sceneOrder(serverUrl: String): List<String> = try {
        val newKey = sceneOrderKey(serverUrl)
        var stored = prefs.getString(newKey)
        if (stored == null) {
            for (legacyKey in legacySceneOrderKeys(serverUrl)) {
                val legacyValue = prefs.getString(legacyKey) ?: continue
                stored = legacyValue
                if (commitSingleKey(newKey, legacyValue)) commitSingleKey(legacyKey, null)
                break
            }
        }
        decodeSceneOrder(stored)
    } catch (e: Exception) {
        emptyList()
    }

    // Presence counts as stored, even if the value does not decode.
    fun hasSceneOrder(serverUrl: String): Boolean = try {
        prefs.getString(sceneOrderKey(serverUrl)) != null || legacySceneOrderKeys(serverUrl).any { prefs.getString(it) != null }
    } catch (e: Exception) {
        false
    }

    fun saveSceneOrder(serverUrl: String, order: List<String>): Boolean {
        var ok = commitSingleKey(sceneOrderKey(serverUrl), if (order.isEmpty()) null else encodeSceneOrder(order))
        if (ok) for (legacyKey in legacySceneOrderKeysOrEmpty(serverUrl)) ok = commitSingleKey(legacyKey, null) && ok
        return ok
    }

    fun clearSceneOrder(serverUrl: String): Boolean {
        var ok = commitSingleKey(sceneOrderKey(serverUrl), null)
        for (legacyKey in legacySceneOrderKeysOrEmpty(serverUrl)) ok = commitSingleKey(legacyKey, null) && ok
        return ok
    }

    private fun legacySceneOrderKeysOrEmpty(serverUrl: String): List<String> = try { legacySceneOrderKeys(serverUrl) } catch (e: Exception) { emptyList() }

    private fun legacySceneOrderKeys(serverUrl: String): List<String> {
        val newKey = sceneOrderKey(serverUrl)
        val found = mutableListOf<String>()
        val inputLegacy = legacySceneOrderKey(serverUrl)
        if (inputLegacy != newKey) found += inputLegacy
        val canonical = normalizeServerKey(serverUrl)
        for (k in prefs.all.keys) {
            if (k.startsWith(SCENE_ORDER_PREFIX) && k != newKey && k !in found && normalizeServerKey(k.removePrefix(SCENE_ORDER_PREFIX)) == canonical) found += k
        }
        return found
    }

    fun loadHoldMode(): Boolean = try {
        prefs.getString(KEY_HOLD_MODE) != "false"
    } catch (e: Exception) {
        true
    }

    fun saveHoldMode(enabled: Boolean): Boolean = commitSingleKey(KEY_HOLD_MODE, enabled.toString())

    fun loadKeepScreenOn(): Boolean = try {
        prefs.getString(KEY_KEEP_SCREEN_ON) != "false"
    } catch (e: Exception) {
        true
    }

    fun saveKeepScreenOn(enabled: Boolean): Boolean = commitSingleKey(KEY_KEEP_SCREEN_ON, enabled.toString())

    fun loadHoldDelayMs(): Int = try {
        parseHoldDelayMs(prefs.getString(KEY_HOLD_DELAY_MS) ?: "") ?: HOLD_DELAY_DEFAULT_MS
    } catch (e: Exception) {
        HOLD_DELAY_DEFAULT_MS
    }

    fun saveHoldDelayMs(ms: Int): Boolean = commitSingleKey(KEY_HOLD_DELAY_MS, ms.toString())

    fun loadPreviewEnabled(): Boolean = try {
        prefs.getString(KEY_PREVIEW_ENABLED) != "false"
    } catch (e: Exception) {
        true
    }

    fun savePreviewEnabled(enabled: Boolean): Boolean = commitSingleKey(KEY_PREVIEW_ENABLED, enabled.toString())

    fun loadPreviewIntervalMs(): Int = try {
        parsePreviewIntervalMs(prefs.getString(KEY_PREVIEW_INTERVAL_MS) ?: "") ?: PREVIEW_INTERVAL_DEFAULT_MS
    } catch (e: Exception) {
        PREVIEW_INTERVAL_DEFAULT_MS
    }

    fun savePreviewIntervalMs(ms: Int): Boolean = commitSingleKey(KEY_PREVIEW_INTERVAL_MS, ms.toString())

    private fun prefsString(key: String): String? = try { prefs.getString(key) } catch (e: Exception) { null }
    private fun SettingsPrefs.Editor.putAny(key: String, v: Any?) {
        when (v) {
            is String -> putString(key, v)
            is Int -> putInt(key, v)
            is Long -> putLong(key, v)
            is Boolean -> putBoolean(key, v)
            is Float -> putFloat(key, v)
            is Set<*> -> putStringSet(key, v.filterIsInstance<String>().toSet())
            null -> remove(key)
            else -> putString(key, v.toString())
        }
    }
    private fun restoreWithRetry(restore: () -> Boolean): Boolean { repeat(3) { if (restore()) return true }; return false }
    private fun deleteKey(alias: String): Boolean {
        try { cipher.deleteEntry(alias); return true } catch (e: Exception) { }
        return try { cipher.deleteEntry(alias); true } catch (e: Exception) { false }
    }
    private fun restoreSnapshot(before: Map<String, *>): Boolean = try { val e = prefs.edit(); for (k in KEYS) { if (k in before) e.putAny(k, before[k]) else e.remove(k) }; e.commit() } catch (e: Exception) { false }
    private fun restoreAll(before: Map<String, *>): Boolean = try { val e = prefs.edit().clear(); for ((k, v) in before) e.putAny(k, v); e.commit() } catch (e: Exception) { false }
    private fun restoreKey(key: String, present: Boolean, value: Any?): Boolean = try { val e = prefs.edit(); if (present) e.putAny(key, value) else e.remove(key); e.commit() } catch (e: Exception) { false }
    private fun commitSingleKey(key: String, value: String?): Boolean {
        var previous: Any? = null
        var previousPresent = false
        var snapshotTaken = false
        try {
            val snap = prefs.all
            previousPresent = key in snap; previous = snap[key]; snapshotTaken = true
        } catch (e: Exception) { }
        val committed = try {
            val editor = prefs.edit()
            if (value == null) editor.remove(key) else editor.putString(key, value)
            editor.commit()
        } catch (e: Exception) {
            false
        }
        val restored = if (committed || !snapshotTaken) true else restoreWithRetry { restoreKey(key, previousPresent, previous) }
        return committed && restored
    }

    private companion object {
        const val FILE = "connection"
        const val KEY_URL = "url"
        const val KEY_PW_IV = "pw_iv"
        const val KEY_PW_CT = "pw_ct"
        const val KEY_PW_ALIAS = "pw_alias"
        const val KEY_HOLD_MODE = "hold_mode_enabled"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_HOLD_DELAY_MS = "hold_delay_ms"
        const val KEY_PREVIEW_ENABLED = "preview_enabled"
        const val KEY_PREVIEW_INTERVAL_MS = "preview_interval_ms"
        const val ALIAS = "obsr_password"
        const val ALIAS_ALT = "obsr_password_2"
        private val KEYS = listOf(KEY_URL, KEY_PW_IV, KEY_PW_CT, KEY_PW_ALIAS)
    }
}

internal interface SettingsPrefs {
    fun getString(key: String): String?
    val all: Map<String, *>
    fun edit(): Editor
    interface Editor { fun putString(key: String, value: String): Editor; fun putInt(key: String, value: Int): Editor; fun putLong(key: String, value: Long): Editor; fun putBoolean(key: String, value: Boolean): Editor; fun putFloat(key: String, value: Float): Editor; fun putStringSet(key: String, value: Set<String>): Editor; fun remove(key: String): Editor; fun clear(): Editor; fun commit(): Boolean }
}
private class AndroidSettingsPrefs(private val prefs: SharedPreferences) : SettingsPrefs {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override val all: Map<String, *> get() = prefs.all
    override fun edit(): SettingsPrefs.Editor = object : SettingsPrefs.Editor {
        private val e = prefs.edit()
        override fun putString(key: String, value: String): SettingsPrefs.Editor = apply { e.putString(key, value) }; override fun putInt(key: String, value: Int): SettingsPrefs.Editor = apply { e.putInt(key, value) }; override fun putLong(key: String, value: Long): SettingsPrefs.Editor = apply { e.putLong(key, value) }; override fun putBoolean(key: String, value: Boolean): SettingsPrefs.Editor = apply { e.putBoolean(key, value) }; override fun putFloat(key: String, value: Float): SettingsPrefs.Editor = apply { e.putFloat(key, value) }; override fun putStringSet(key: String, value: Set<String>): SettingsPrefs.Editor = apply { e.putStringSet(key, value) }; override fun remove(key: String): SettingsPrefs.Editor = apply { e.remove(key) }
        override fun clear(): SettingsPrefs.Editor = apply { e.clear() }; override fun commit(): Boolean = e.commit()
    }
}
internal interface PasswordCipher {
    fun encrypt(password: String, alias: String): Pair<String, String>
    fun decrypt(ivText: String, ctText: String, alias: String): String
    fun deleteEntry(alias: String)
}

private object AndroidPasswordCipher : PasswordCipher {
    override fun encrypt(password: String, alias: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(cipher.iv) to encoder.encodeToString(cipher.doFinal(password.toByteArray(Charsets.UTF_8)))
    }
    override fun decrypt(ivText: String, ctText: String, alias: String): String {
        val key = existingKey(alias) ?: throw IllegalStateException("no keystore key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, Base64.getDecoder().decode(ivText)))
        return String(cipher.doFinal(Base64.getDecoder().decode(ctText)), Charsets.UTF_8)
    }
    override fun deleteEntry(alias: String) { keyStore().deleteEntry(alias) }
    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun existingKey(alias: String): SecretKey? = keyStore().getKey(alias, null) as? SecretKey
    private fun getOrCreateKey(alias: String): SecretKey {
        existingKey(alias)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey() as SecretKey
    }
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
}

internal const val HOLD_DELAY_DEFAULT_MS = 500

internal fun parseHoldDelayMs(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.any { it !in '0'..'9' }) return null
    return trimmed.toIntOrNull()?.takeIf { it in 0..1000 }
}

internal const val PREVIEW_INTERVAL_DEFAULT_MS = 1000

internal fun parsePreviewIntervalMs(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.any { it !in '0'..'9' }) return null
    return trimmed.toIntOrNull()?.takeIf { it in 100..5000 }
}

internal fun isBadKeyError(e: Throwable): Boolean {
    var cause: Throwable? = e
    val seen = mutableSetOf<Throwable>()
    while (cause != null && seen.add(cause)) {
        if (cause is KeyPermanentlyInvalidatedException || cause is InvalidKeyException ||
            cause is UnrecoverableKeyException || cause is KeyStoreException || cause is ProviderException) return true
        cause = cause.cause
    }
    return false
}

internal fun isTransientKeystoreError(e: Throwable): Boolean {
    var cause: Throwable? = e
    val seen = mutableSetOf<Throwable>()
    var transient = false
    while (cause != null && seen.add(cause)) {
        if (cause is KeyPermanentlyInvalidatedException || cause is InvalidKeyException ||
            cause is UnrecoverableKeyException || cause is BadPaddingException) return false
        if (cause is KeyStoreException || cause is ProviderException) transient = true
        cause = cause.cause
    }
    return transient
}
