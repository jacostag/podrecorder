package com.podrecorder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class CredentialStoreTest {

    private class InMemoryStorage : KeyValueStorage {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private class TestAesGcmCipher : SecretCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plaintext)
        }

        override fun decrypt(ciphertext: ByteArray): ByteArray {
            val ivLen = ciphertext[0].toInt() and 0xFF
            val iv = ciphertext.copyOfRange(1, 1 + ivLen)
            val payload = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(payload)
        }
    }

    @Test
    fun encryptsSecretsAtRestAndRoundTrips() {
        val storage = InMemoryStorage()
        val store = CredentialStore(
            storage = storage,
            cipher = TestAesGcmCipher(),
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) },
        )

        val secret = "super-secret-castopod-pass"
        store.putSecret(CredentialStore.KEY_CASTOPOD_PASSWORD, secret)

        val storedRaw = storage.map[CredentialStore.KEY_CASTOPOD_PASSWORD]!!
        assertFalse("Secret must never be stored in plaintext", storedRaw.contains(secret))
        assertEquals(secret, store.getSecret(CredentialStore.KEY_CASTOPOD_PASSWORD))

        store.removeSecret(CredentialStore.KEY_CASTOPOD_PASSWORD)
        assertNull(store.getSecret(CredentialStore.KEY_CASTOPOD_PASSWORD))
    }
}
