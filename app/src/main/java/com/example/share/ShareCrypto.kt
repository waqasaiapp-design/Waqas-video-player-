package com.example.share

import android.content.ContentResolver
import android.net.Uri
import android.util.Base64
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic helpers for offline P2P transfers:
 * - 256-bit random pairing tokens
 * - AES-256-GCM authenticated encryption per transfer chunk
 * - HMAC-SHA256 pairing verification proof
 * - Streaming SHA-256 file integrity hashing (safe for 1 GB+ files)
 * - Path traversal sanitization for received filenames
 */
object ShareCrypto {
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val HASH_BUFFER_SIZE = 128 * 1024
    private val secureRandom = SecureRandom()

    fun generatePairingToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun generateShortId(): String {
        val bytes = ByteArray(8)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * 6-digit Short Authentication String (SAS) shown on both phones so users can confirm pairing.
     */
    fun deriveVerificationCode(token: String, deviceId: String = ""): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$token:$deviceId:WAQAS_SAS".toByteArray(Charsets.UTF_8))
        val value = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return "%06d".format(value % 1_000_000)
    }

    fun deriveAesKey(token: String): SecretKeySpec {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("WAQAS_SHARE_AES256:$token".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(hash, "AES")
    }

    fun computeHmacProof(token: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val raw = mac.doFinal(nonce.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        if (ab.size != bb.size) return false
        var diff = 0
        for (i in ab.indices) {
            diff = diff or (ab[i].toInt() xor bb[i].toInt())
        }
        return diff == 0
    }

    /**
     * Encrypts raw chunk bytes using AES-256-GCM. Returns [12-byte IV || ciphertext+tag].
     */
    fun encryptChunk(token: String, plain: ByteArray, length: Int = plain.size): ByteArray {
        val iv = ByteArray(GCM_IV_BYTES)
        secureRandom.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey(token), GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plain, 0, length)
        val out = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(encrypted, 0, out, iv.size, encrypted.size)
        return out
    }

    /**
     * Decrypts [12-byte IV || ciphertext+tag] using AES-256-GCM.
     */
    fun decryptChunk(token: String, packet: ByteArray): ByteArray {
        require(packet.size > GCM_IV_BYTES + 16) { "Encrypted chunk too short" }
        val iv = packet.copyOfRange(0, GCM_IV_BYTES)
        val cipherText = packet.copyOfRange(GCM_IV_BYTES, packet.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(token), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    fun computeSha256(resolver: ContentResolver, uri: Uri): String {
        resolver.openInputStream(uri)?.use { stream ->
            return computeSha256(stream)
        } ?: return ""
    }

    fun computeSha256(file: File): String {
        FileInputStream(file).use { stream ->
            return computeSha256(stream)
        }
    }

    fun computeSha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            md.update(buffer, 0, read)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Strips directory traversal tokens and illegal filesystem characters.
     */
    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\x00-\\x1F:*?\"<>|]"), "_")
            .replace("..", "_")
            .trim()
        return if (base.isBlank() || base == ".") "received_${System.currentTimeMillis()}" else base.take(180)
    }

    fun sanitizeSubPath(raw: String): String {
        return raw.split('/', '\\')
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .map { it.replace(Regex("[\\x00-\\x1F:*?\"<>|]"), "_").take(64) }
            .joinToString("/")
    }
}
