package com.twilightecho.android.playbackhost.smb

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class SmbServerConfig(
    val serverId: String = "default",
    val address: String,
    val host: String,
    val port: Int = Smb2Client.DEFAULT_PORT,
    val share: String? = null,
    val basePath: String = "",
    val domain: String = "",
    val username: String = "",
    val password: String = ""
)

interface SmbCredentialCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

internal class AesGcmCredentialCipher(
    private val secretKeyProvider: () -> SecretKey
) : SmbCredentialCipher {
    private val random = SecureRandom()

    override fun encrypt(plain: ByteArray): ByteArray {
        val key = secretKeyProvider()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(12).also { random.nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plain)
        return byteArrayOf(FORMAT_VERSION) + iv + encrypted
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > 13 && ciphertext[0] == FORMAT_VERSION) { "凭据格式无效" }
        val iv = ciphertext.copyOfRange(1, 13)
        val payload = ciphertext.copyOfRange(13, ciphertext.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKeyProvider(), GCMParameterSpec(128, iv))
        return cipher.doFinal(payload)
    }

    companion object {
        private const val FORMAT_VERSION: Byte = 1

        fun androidKeyStore(alias: String = "twilight_smb_credentials_v1"): AesGcmCredentialCipher =
            AesGcmCredentialCipher {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                (ks.getKey(alias, null) as? SecretKey) ?: run {
                    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                    gen.init(
                        KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                        )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256)
                            .setRandomizedEncryptionRequired(false)
                            .build()
                    )
                    gen.generateKey()
                }
            }

        fun forTesting(rawKey: ByteArray = ByteArray(32) { (it + 11).toByte() }): AesGcmCredentialCipher =
            AesGcmCredentialCipher { SecretKeySpec(rawKey.copyOf(32), "AES") }
    }
}

/**
 * Keystore AES-256-GCM encrypted store for SMB/CIFS server credentials in `filesDir/smb-credentials.bin`.
 */
class SmbCredentialsStore internal constructor(
    private val file: File,
    private val cipher: SmbCredentialCipher
) {
    constructor(directory: File) : this(
        file = File(directory, "smb-credentials.bin"),
        cipher = AesGcmCredentialCipher.androidKeyStore()
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): SmbServerConfig? = synchronized(lock) {
        if (!file.isFile) return null
        return runCatching {
            val plain = cipher.decrypt(file.readBytes())
            json.decodeFromString<SmbServerConfig>(plain.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    fun save(config: SmbServerConfig) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val encoded = json.encodeToString(config).toByteArray(Charsets.UTF_8)
        val encrypted = cipher.encrypt(encoded)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(encrypted)
            out.flush()
            runCatching { out.fd.sync() }
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun clear() = synchronized(lock) {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }
}
