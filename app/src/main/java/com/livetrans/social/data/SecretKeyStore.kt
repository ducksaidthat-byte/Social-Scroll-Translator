package com.livetrans.social.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretKeyStore {
    fun saveApiKey(key: String)
    fun getApiKey(): String?
    fun clearApiKey()
}

/**
 * Stores the AI provider API key encrypted with an AES-256-GCM key held in AndroidKeyStore.
 * Only the Base64-encoded IV and ciphertext are written to private SharedPreferences.
 */
class AndroidKeystoreSecretStore(context: Context) : SecretKeyStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    override fun saveApiKey(key: String) {
        synchronized(lock) {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(key.toByteArray(Charsets.UTF_8))

            val encodedIv = Base64.encodeToString(iv, Base64.NO_WRAP)
            val encodedCiphertext = Base64.encodeToString(ciphertext, Base64.NO_WRAP)

            prefs.edit()
                .putString(KEY_IV, encodedIv)
                .putString(KEY_CIPHERTEXT, encodedCiphertext)
                .apply()
        }
    }

    override fun getApiKey(): String? {
        synchronized(lock) {
            val encodedIv = prefs.getString(KEY_IV, null) ?: return null
            val encodedCiphertext = prefs.getString(KEY_CIPHERTEXT, null) ?: return null

            return try {
                val iv = Base64.decode(encodedIv, Base64.NO_WRAP)
                val ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP)
                val secretKey = getExistingSecretKey() ?: return null

                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
                clearApiKeyLocked()
                null
            } catch (_: ProviderException) {
                null
            } catch (_: IllegalArgumentException) {
                clearApiKeyLocked()
                null
            }
        }
    }

    override fun clearApiKey() {
        synchronized(lock) {
            clearApiKeyLocked()
        }
    }

    private fun clearApiKeyLocked() {
        prefs.edit()
            .remove(KEY_IV)
            .remove(KEY_CIPHERTEXT)
            .apply()
    }

    private fun getExistingSecretKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_SIZE_BITS)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "livetrans_ai_api_key"
        const val PREFS_NAME = "livetrans_secret_prefs"
        const val KEY_IV = "ai_api_key_iv"
        const val KEY_CIPHERTEXT = "ai_api_key_ciphertext"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_SIZE_BITS = 256
        const val GCM_TAG_LENGTH_BITS = 128
    }
}
