package com.nammahisab.nammahisab.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and persists the owner's CAM++ speaker embedding using
 * Android Keystore (AES/GCM/NoPadding).
 */
class OwnerVoiceStore(private val context: Context) {
    private val profileFile = File(context.filesDir, "owner_campplus_profile.enc")

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "nammahisab_owner_voice_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
    }

    fun hasProfile(): Boolean = profileFile.exists() && profileFile.length() > IV_LENGTH

    fun deleteProfile(): Boolean {
        return if (profileFile.exists()) profileFile.delete() else true
    }

    fun saveEmbedding(embedding: FloatArray) {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(embedding.size)
            for (v in embedding) out.writeFloat(v)
        }
        val plainBytes = baos.toByteArray()

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainBytes)

        profileFile.outputStream().buffered().use { out ->
            out.write(iv.size)
            out.write(iv)
            out.write(encrypted)
        }
    }

    fun loadEmbedding(): FloatArray? {
        if (!hasProfile()) return null
        return try {
            val all = profileFile.readBytes()
            val ivLen = all[0].toInt() and 0xFF
            val iv = all.copyOfRange(1, 1 + ivLen)
            val cipherText = all.copyOfRange(1 + ivLen, all.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            val plain = cipher.doFinal(cipherText)

            DataInputStream(ByteArrayInputStream(plain)).use { input ->
                val count = input.readInt()
                FloatArray(count) { input.readFloat() }
            }
        } catch (_: Exception) {
            profileFile.delete()
            null
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
