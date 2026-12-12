package io.github.somecomputerguy.obsremote.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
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
            if (ivText == null && ctText == null) {
                ConnectionSettings(url, "")
            } else if (ivText == null || ctText == null) {
                ConnectionSettings(url, "", passwordUnreadable = true)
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
                    ConnectionSettings(url, "", passwordUnreadable = true)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun save(settings: ConnectionSettings): Boolean {
        return try {
            val editor = prefs.edit().putString(KEY_URL, settings.url)
            if (settings.password.isEmpty()) {
                editor.remove(KEY_PW_IV).remove(KEY_PW_CT).commit()
            } else {
                val encrypted = try {
                    encrypt(settings.password)
                } catch (e: Exception) {
                    if (e is InvalidKeyException || e is UnrecoverableKeyException) {
                        try {
                            keyStore().deleteEntry(ALIAS)
                            encrypt(settings.password)
                        } catch (e: Exception) {
                            return false
                        }
                    } else {
                        return false
                    }
                }
                editor.putString(KEY_PW_IV, encrypted.first)
                    .putString(KEY_PW_CT, encrypted.second)
                    .commit()
            }
        } catch (e: Exception) {
            false
        }
    }

    fun clear(): Boolean {
        val committed = try {
            prefs.edit().clear().commit()
        } catch (e: Exception) {
            false
        }
        if (committed) {
            try {
                keyStore().deleteEntry(ALIAS)
            } catch (e: Exception) {
                // Best effort: preferences are gone, a leftover key is harmless.
            }
        }
        return committed
    }

    private fun encrypt(password: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encoder = Base64.getEncoder()
        val iv = encoder.encodeToString(cipher.iv)
        val ct = encoder.encodeToString(cipher.doFinal(password.toByteArray(Charsets.UTF_8)))
        return iv to ct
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
