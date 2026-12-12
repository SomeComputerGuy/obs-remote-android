package io.github.somecomputerguy.obsremote.data

import android.content.Context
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

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): ConnectionSettings? {
        val url = prefs.getString(KEY_URL, null) ?: return null
        return try {
            val ivText = prefs.getString(KEY_PW_IV, null)
            val ctText = prefs.getString(KEY_PW_CT, null)
            if (ivText == null && ctText == null) {
                ConnectionSettings(url, "")
            } else if (ivText == null || ctText == null) {
                ConnectionSettings(url, "", passwordUnreadable = true)
            } else {
                try {
                    ConnectionSettings(url, decryptStored(ivText, ctText))
                } catch (e: Exception) {
                    if (!isTransientKeystoreError(e)) {
                        ConnectionSettings(url, "", passwordUnreadable = true)
                    } else try {
                        ConnectionSettings(url, decryptStored(ivText, ctText))
                    } catch (e2: Exception) {
                        ConnectionSettings(url, "", passwordUnreadable = true)
                    }
                }
            }
        } catch (e: Exception) {
            ConnectionSettings(url, "", passwordUnreadable = true)
        }
    }

    fun save(settings: ConnectionSettings): Boolean {
        val before = prefs.all
        val committed = try {
            val editor = prefs.edit().putString(KEY_URL, settings.url)
            if (settings.password.isEmpty()) {
                if (settings.passwordUnreadable) editor.commit()
                else editor.remove(KEY_PW_IV).remove(KEY_PW_CT).remove(KEY_PW_ALIAS).commit()
            } else {
                val currentAlias = prefs.getString(KEY_PW_ALIAS, ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT } ?: ALIAS
                var result: Pair<String, Pair<String, String>>? = null
                try {
                    result = currentAlias to encrypt(settings.password, currentAlias)
                } catch (e: Exception) {
                    if (!isBadKeyError(e)) return false
                    val newAlias = if (currentAlias == ALIAS) ALIAS_ALT else ALIAS
                    result = try {
                        newAlias to encrypt(settings.password, newAlias)
                    } catch (e: Exception) {
                        if (!isBadKeyError(e)) return false
                        try { keyStore().deleteEntry(newAlias) } catch (e: Exception) { return false }
                        try { newAlias to encrypt(settings.password, newAlias) } catch (e: Exception) { return false }
                    }
                }
                val finalResult = result ?: return false
                val written = editor
                    .putString(KEY_PW_ALIAS, finalResult.first)
                    .putString(KEY_PW_IV, finalResult.second.first)
                    .putString(KEY_PW_CT, finalResult.second.second)
                    .commit()
                if (written && finalResult.first != currentAlias) {
                    try {
                        keyStore().deleteEntry(currentAlias)
                    } catch (e: Exception) {
                        // New ciphertext is committed; a leftover old key is harmless.
                    }
                }
                written
            }
        } catch (e: Exception) {
            false
        }
        if (!committed) restoreSnapshot(before)
        return committed
    }

    fun clear(): Boolean {
        val before = prefs.all
        val committed = try {
            prefs.edit().clear().commit()
        } catch (e: Exception) {
            false
        }
        if (committed) {
            // Best effort per key: preferences are gone, a leftover key is harmless.
            try { keyStore().deleteEntry(ALIAS) } catch (e: Exception) { }
            try { keyStore().deleteEntry(ALIAS_ALT) } catch (e: Exception) { }
        } else restoreAll(before)
        return committed
    }

    private fun restoreSnapshot(before: Map<String, *>) { try { val e = prefs.edit(); for (k in KEYS) { val v = before[k] as? String; if (v == null) e.remove(k) else e.putString(k, v) }; e.commit() } catch (e: Exception) { } }
    private fun restoreAll(before: Map<String, *>) { try { val e = prefs.edit().clear(); for ((k, v) in before) if (v is String) e.putString(k, v); e.commit() } catch (e: Exception) { } }

    private fun decryptStored(ivText: String, ctText: String): String {
        val alias = prefs.getString(KEY_PW_ALIAS, ALIAS)?.takeIf { it == ALIAS || it == ALIAS_ALT } ?: ALIAS
        val key = existingKey(alias) ?: throw IllegalStateException("no keystore key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, Base64.getDecoder().decode(ivText)))
        return String(cipher.doFinal(Base64.getDecoder().decode(ctText)), Charsets.UTF_8)
    }

    private fun encrypt(password: String, alias: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
        val encoder = Base64.getEncoder()
        val iv = encoder.encodeToString(cipher.iv)
        val ct = encoder.encodeToString(cipher.doFinal(password.toByteArray(Charsets.UTF_8)))
        return iv to ct
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(alias: String): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    private fun getOrCreateKey(alias: String): SecretKey {
        existingKey(alias)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey() as SecretKey
    }

    private companion object {
        const val FILE = "connection"
        const val KEY_URL = "url"
        const val KEY_PW_IV = "pw_iv"
        const val KEY_PW_CT = "pw_ct"
        const val KEY_PW_ALIAS = "pw_alias"
        const val ALIAS = "obsr_password"
        const val ALIAS_ALT = "obsr_password_2"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        private val KEYS = listOf(KEY_URL, KEY_PW_IV, KEY_PW_CT, KEY_PW_ALIAS)
    }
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
