package com.podrecorder.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** Android Keystore AES-256-GCM cipher; prepends the 12-byte IV to the ciphertext. */
class AndroidKeystoreCipher(
    private val alias: String = "podrecorder_credentials_key",
) : SecretCipher {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plaintext)
        return byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + encrypted
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val ivLen = ciphertext[0].toInt() and 0xFF
        val iv = ciphertext.copyOfRange(1, 1 + ivLen)
        val payload = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(payload)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.getKey(alias, null)?.let { return it as SecretKey }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}

private class SharedPreferencesStorage(private val prefs: SharedPreferences) : KeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/** Stores upload credentials encrypted at rest; never writes plaintext secrets. */
class CredentialStore(
    private val storage: KeyValueStorage,
    private val cipher: SecretCipher,
    private val encodeBase64: (ByteArray) -> String = { Base64.encodeToString(it, Base64.NO_WRAP) },
    private val decodeBase64: (String) -> ByteArray = { Base64.decode(it, Base64.NO_WRAP) },
) {
    constructor(context: Context) : this(
        storage = SharedPreferencesStorage(
            context.getSharedPreferences("encrypted_credentials", Context.MODE_PRIVATE),
        ),
        cipher = AndroidKeystoreCipher(),
    )

    fun putSecret(key: String, value: String) {
        val encrypted = cipher.encrypt(value.encodeToByteArray())
        storage.putString(key, encodeBase64(encrypted))
    }

    fun getSecret(key: String): String? {
        val encoded = storage.getString(key) ?: return null
        return cipher.decrypt(decodeBase64(encoded)).decodeToString()
    }

    fun removeSecret(key: String) = storage.remove(key)

    fun removeServerSecrets(serverId: String) {
        removeSecret(serverUserKey(serverId))
        removeSecret(serverPassKey(serverId))
        removeSecret(serverTokenKey(serverId))
    }

    companion object {
        const val KEY_CASTOPOD_USERNAME = "castopod_username"
        const val KEY_CASTOPOD_PASSWORD = "castopod_password"
        const val KEY_KUTPOD_BEARER_TOKEN = "kutpod_bearer_token"

        fun serverUserKey(serverId: String) = "server_${serverId}_user"
        fun serverPassKey(serverId: String) = "server_${serverId}_pass"
        fun serverTokenKey(serverId: String) = "server_${serverId}_token"
    }
}
