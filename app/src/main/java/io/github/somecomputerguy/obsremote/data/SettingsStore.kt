package io.github.somecomputerguy.obsremote.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): ConnectionSettings? {
        return try {
            val url = prefs.getString(KEY_URL, null) ?: return null
            val ivText = prefs.getString(KEY_PW_IV, null)
            val ctText = prefs.getString(KEY_PW_CT, null)
            if (ivText == null || ctText == null) {
                if (ivText != null || ctText != null) dropCiphertext()
                ConnectionSettings(url, "")
            } else {
                try {
                    val key = existingKey() ?: throw IllegalStateException("no keystore key")
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        key,
                        GCMParameterSpec(TAG_BITS, Base64.getDecoder().decode(ivText)),
                    )
                    val plain = cipher.doFinal(Base64.getDecoder().decode(ctText))
                    ConnectionSettings(url, String(plain, Charsets.UTF_8))
                } catch (e: Exception) {
                    dropCiphertext()
                    ConnectionSettings(url, "")
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun save(settings: ConnectionSettings) {
        val editor = prefs.edit().putString(KEY_URL, settings.url)
        if (settings.password.isEmpty()) {
            editor.remove(KEY_PW_IV).remove(KEY_PW_CT)
        } else {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(settings.password.toByteArray(Charsets.UTF_8))
            val encoder = Base64.getEncoder()
            editor.putString(KEY_PW_IV, encoder.encodeToString(iv))
            editor.putString(KEY_PW_CT, encoder.encodeToString(ct))
        }
        // commit(): a rare explicit save that must survive immediate process death.
        editor.commit()
    }

    fun clear() {
        prefs.edit().clear().commit()
        try {
            keyStore().deleteEntry(ALIAS)
        } catch (e: Exception) {
            // Best effort: preferences are already gone, a leftover key is harmless.
        }
    }

    private fun dropCiphertext() {
        try {
            prefs.edit().remove(KEY_PW_IV).remove(KEY_PW_CT).apply()
        } catch (e: Exception) {
            // load() must never throw.
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? = keyStore().getKey(ALIAS, null) as? SecretKey

    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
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
        const val ALIAS = "obsr_password"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
    }
}
