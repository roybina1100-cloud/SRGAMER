package com.example.security

import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM vault cipher used to protect bundled modules, local workspace state,
 * and hidden backend payload fields.
 */
object VaultCipher {

    private const val MAGIC_HEADER = "SRVT"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val STRING_PREFIX = "enc1:"

    private val maskedSeed = intArrayOf(
        41, 214, 186, 133, 60, 155, 99, 82,
        227, 99, 245, 22, 4, 161, 37, 56,
        162, 62, 154, 51, 169, 48, 72, 153,
        92, 238, 97, 247, 36, 84, 149, 191
    )

    private val random = SecureRandom()

    private val aesKeySpec: SecretKeySpec by lazy {
        val raw = ByteArray(maskedSeed.size) { i ->
            (maskedSeed[i] xor ((i * 37 + 0x5A) and 0xFF)).toByte()
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        raw.fill(0)
        SecretKeySpec(digest, "AES").also { digest.fill(0) }
    }

    fun secureWipe(data: ByteArray) {
        data.fill(0)
    }

    fun vaultSlotName(originalFileName: String): String {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(originalFileName.toByteArray(StandardCharsets.UTF_8))
        val hex = hash.joinToString("") { "%02x".format(it) }
        return "v_${hex.take(16)}.dat"
    }

    fun encryptBytes(plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKeySpec, GCMParameterSpec(TAG_BITS, iv))
        val encrypted = cipher.doFinal(plain)
        val header = MAGIC_HEADER.toByteArray(StandardCharsets.US_ASCII)
        return ByteArray(header.size + iv.size + encrypted.size).apply {
            System.arraycopy(header, 0, this, 0, header.size)
            System.arraycopy(iv, 0, this, header.size, iv.size)
            System.arraycopy(encrypted, 0, this, header.size + iv.size, encrypted.size)
        }
    }

    fun isEncryptedBlob(blob: ByteArray): Boolean {
        val headerLen = MAGIC_HEADER.length
        if (blob.size <= headerLen + IV_BYTES + 16) return false
        val header = String(blob, 0, headerLen, StandardCharsets.US_ASCII)
        return header == MAGIC_HEADER
    }

    fun decryptBytes(blob: ByteArray): ByteArray {
        val headerLen = MAGIC_HEADER.length
        require(isEncryptedBlob(blob)) { "Unencrypted vault blob rejected" }
        val iv = blob.copyOfRange(headerLen, headerLen + IV_BYTES)
        val payload = blob.copyOfRange(headerLen + IV_BYTES, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aesKeySpec, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(payload)
    }

    fun encryptText(plainText: String): String {
        if (plainText.isEmpty() || plainText.startsWith(STRING_PREFIX)) return plainText
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKeySpec, GCMParameterSpec(TAG_BITS, iv))
        val ct = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + ct.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(ct, 0, this, iv.size, ct.size)
        }
        val encoded = try {
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Throwable) {
            java.util.Base64.getEncoder().encodeToString(combined)
        }
        return STRING_PREFIX + encoded
    }

    fun decryptText(encoded: String): String {
        if (!encoded.startsWith(STRING_PREFIX)) return encoded
        return runCatching {
            val payload = encoded.removePrefix(STRING_PREFIX)
            val combined = try {
                Base64.decode(payload, Base64.NO_WRAP)
            } catch (_: Throwable) {
                java.util.Base64.getDecoder().decode(payload)
            }
            if (combined.size <= IV_BYTES + 16) return encoded
            val iv = combined.copyOfRange(0, IV_BYTES)
            val ct = combined.copyOfRange(IV_BYTES, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKeySpec, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        }.getOrDefault(encoded)
    }

    /**
     * Unwraps single or nested SRVT binary AES-256-GCM blobs and enc1: Base64 payloads
     * completely in memory, returning (plaintextBytes, wasEncrypted).
     */
    fun decryptAnyToPlaintextBytes(rawBytes: ByteArray): Pair<ByteArray, Boolean> {
        var current = rawBytes
        var decryptedAny = false
        repeat(6) {
            if (isEncryptedBlob(current)) {
                val next = runCatching { decryptBytes(current) }.getOrNull() ?: return current to decryptedAny
                current = next
                decryptedAny = true
            } else {
                val asText = runCatching { String(current, StandardCharsets.UTF_8) }.getOrNull()?.trim()
                if (asText != null && asText.startsWith(STRING_PREFIX)) {
                    val decoded = decryptText(asText)
                    if (decoded != asText) {
                        current = decoded.toByteArray(StandardCharsets.UTF_8)
                        decryptedAny = true
                    } else {
                        return current to decryptedAny
                    }
                } else {
                    return current to decryptedAny
                }
            }
        }
        return current to decryptedAny
    }

    fun decryptAnyText(rawText: String): Pair<String, Boolean> {
        var current = rawText
        var decryptedAny = false
        repeat(6) {
            val trimmed = current.trim()
            if (!trimmed.startsWith(STRING_PREFIX)) return current to decryptedAny
            val next = decryptText(trimmed)
            if (next == trimmed) return current to decryptedAny
            current = next
            decryptedAny = true
        }
        return current to decryptedAny
    }
}
