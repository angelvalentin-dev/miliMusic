package com.metrolist.desktop.features

import java.io.File
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// Cifrado autenticado AES-256-GCM + PBKDF2-HMAC-SHA256 para respaldos protegidos y copias automáticas.
object DesktopSecureBackup {
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'L'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val ITERATIONS = 100_000
    private val rng = SecureRandom()

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(SALT_LEN).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rng.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plain)
        return ByteBuffer.allocate(MAGIC.size + SALT_LEN + IV_LEN + ciphertext.size)
            .put(MAGIC)
            .put(salt)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    fun decrypt(blob: ByteArray, password: String): ByteArray? = runCatching {
        if (blob.size < MAGIC.size + SALT_LEN + IV_LEN + 16) return null
        for (i in MAGIC.indices) {
            if (blob[i] != MAGIC[i]) return null
        }
        val buf = ByteBuffer.wrap(blob)
        buf.position(MAGIC.size)
        val salt = ByteArray(SALT_LEN).also { buf.get(it) }
        val iv = ByteArray(IV_LEN).also { buf.get(it) }
        val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.doFinal(ciphertext)
    }.getOrNull()

    fun rotateAutoBackups(backupDir: File, maxKeep: Int = 5) {
        if (!backupDir.exists()) return
        val files = backupDir.listFiles { f -> f.isFile && (f.name.endsWith(".backup") || f.name.endsWith(".milibak")) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(maxKeep.coerceAtLeast(1)).forEach { runCatching { it.delete() } }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
        val secret = factory.generateSecret(spec).encoded
        return SecretKeySpec(secret, "AES")
    }
}
