package com.mwbm.clearlist.di

import com.google.crypto.tink.Aead
import com.mwbm.clearlist.core.datastore.SecretKeyProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Robolectric has no Android Keystore: Hilt tests seal secrets with AES-GCM in memory, laid out as the Keystore AEAD does. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [SecretKeyModule::class])
object TestSecretKeyModule {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Provides
    fun secretKey(): SecretKeyProvider =
        SecretKeyProvider {
            object : Aead {
                override fun encrypt(
                    plaintext: ByteArray,
                    associatedData: ByteArray,
                ): ByteArray {
                    val iv = ByteArray(12).also(SecureRandom()::nextBytes)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                    cipher.updateAAD(associatedData)
                    return iv + cipher.doFinal(plaintext)
                }

                override fun decrypt(
                    ciphertext: ByteArray,
                    associatedData: ByteArray,
                ): ByteArray {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext, 0, 12))
                    cipher.updateAAD(associatedData)
                    return cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
                }
            }
        }
}
