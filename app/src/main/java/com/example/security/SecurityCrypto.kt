package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Cryptographic core for WAQAS VIDEO PLAYER Lock Center:
 * - Android Keystore-backed AES-256 master key (never written to disk)
 * - Streaming chunked AES-256-GCM authenticated encryption (safe for large 4K videos)
 * - Per-chunk unique derived nonces + AAD binding header and chunk index
 * - PBKDF2-HMAC-SHA256 password-based PIN & recovery-code hashing with constant-time verify
 */
object SecurityCrypto {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "waqas_vault_master_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val IV_LENGTH_BYTES = 12
    const val DEFAULT_CHUNK_SIZE_BYTES = 256 * 1024 // 256 KB per authenticated chunk
    private val MAGIC_HEADER = "WQSVLT01".toByteArray(Charsets.US_ASCII)

    const val PIN_PBKDF2_ITERATIONS = 120_000
    const val LEGACY_PIN_PBKDF2_ITERATIONS = 12_000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val secureRandom = SecureRandom()

    data class DerivedSecret(
        val saltBase64: String,
        val hashBase64: String,
        val iterations: Int
    )

    data class StreamEncryptSummary(
        val plaintextBytes: Long,
        val encryptedBytes: Long,
        val sha256Hex: String,
        val chunkCount: Int
    )

    data class StreamDecryptSummary(
        val plaintextBytes: Long,
        val sha256Hex: String
    )

    @Synchronized
    fun getOrCreateKeystoreMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            // We generate unique per-chunk IVs explicitly for streaming chunked GCM
            .setRandomizedEncryptionRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }

    fun derivePinHash(pin: String, salt: ByteArray, iterations: Int = PIN_PBKDF2_ITERATIONS): ByteArray {
        val chars = pin.toCharArray()
        return try {
            val spec = PBEKeySpec(chars, salt, iterations, PBKDF2_KEY_BITS)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            chars.fill('\u0000')
        }
    }

    fun hashSecret(secret: String, iterations: Int = PIN_PBKDF2_ITERATIONS): DerivedSecret {
        val salt = generateSalt()
        val hash = derivePinHash(secret, salt, iterations)
        return DerivedSecret(
            saltBase64 = Base64.encodeToString(salt, Base64.NO_WRAP),
            hashBase64 = Base64.encodeToString(hash, Base64.NO_WRAP),
            iterations = iterations
        )
    }

    fun verifySecret(
        candidate: String,
        saltBase64: String?,
        hashBase64: String?,
        iterations: Int = PIN_PBKDF2_ITERATIONS
    ): Boolean {
        if (candidate.isEmpty() || saltBase64.isNullOrBlank() || hashBase64.isNullOrBlank()) return false
        return runCatching {
            val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
            val expected = Base64.decode(hashBase64, Base64.NO_WRAP)
            val actual = derivePinHash(candidate, salt, iterations.coerceAtLeast(1000))
            MessageDigest.isEqual(expected, actual)
        }.getOrDefault(false)
    }

    fun generateRecoveryCode(): String {
        val sb = StringBuilder(14)
        for (i in 0 until 12) {
            if (i > 0 && i % 4 == 0) sb.append('-')
            sb.append(RECOVERY_ALPHABET[secureRandom.nextInt(RECOVERY_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalizeRecoveryCode(raw: String): String {
        return raw.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
    }

    fun encryptSmallBytes(plaintext: ByteArray, key: SecretKey): ByteArray {
        val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(MAGIC_HEADER.size + IV_LENGTH_BYTES + ciphertext.size)
            .put(MAGIC_HEADER)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    fun decryptSmallBytes(encrypted: ByteArray, key: SecretKey): ByteArray {
        val minSize = MAGIC_HEADER.size + IV_LENGTH_BYTES + 16
        if (encrypted.size < minSize) throw IOException("Encrypted metadata is truncated or corrupted.")
        val magic = encrypted.copyOfRange(0, MAGIC_HEADER.size)
        if (!magic.contentEquals(MAGIC_HEADER)) {
            throw IOException("Unrecognized vault encryption header.")
        }
        val iv = encrypted.copyOfRange(MAGIC_HEADER.size, MAGIC_HEADER.size + IV_LENGTH_BYTES)
        val ciphertext = encrypted.copyOfRange(MAGIC_HEADER.size + IV_LENGTH_BYTES, encrypted.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    /**
     * Encrypts an arbitrary-sized input stream using chunked authenticated AES-256-GCM.
     * Writes header (`WQSVLT01` + chunkSize + expectedTotalSize + baseIv) followed by
     * length-prefixed authenticated ciphertext chunks.
     */
    fun encryptStream(
        input: InputStream,
        output: OutputStream,
        key: SecretKey,
        expectedTotalBytes: Long = -1L,
        chunkSize: Int = DEFAULT_CHUNK_SIZE_BYTES,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): StreamEncryptSummary {
        val baseIv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val header = buildChunkHeader(chunkSize, baseIv)
        val dataOut = DataOutputStream(BufferedOutputStream(output, 64 * 1024))
        val bufferedIn = BufferedInputStream(input, 64 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")

        dataOut.write(header)
        var encryptedBytes = header.size.toLong()
        var plaintextBytes = 0L
        var chunkIndex = 0L
        val buffer = ByteArray(chunkSize)

        while (true) {
            val read = readFullChunk(bufferedIn, buffer)
            if (read <= 0) break

            digest.update(buffer, 0, read)
            plaintextBytes += read

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, deriveChunkIv(baseIv, chunkIndex)))
            cipher.updateAAD(buildChunkAad(header, chunkIndex))
            val ciphertext = cipher.doFinal(buffer, 0, read)

            dataOut.writeInt(ciphertext.size)
            dataOut.write(ciphertext)
            encryptedBytes += 4L + ciphertext.size
            chunkIndex++
            onProgress(plaintextBytes, expectedTotalBytes)
        }

        // Write end-of-stream marker (0) so truncation is strictly detectable
        dataOut.writeInt(0)
        dataOut.writeLong(plaintextBytes)
        encryptedBytes += 12L
        dataOut.flush()

        return StreamEncryptSummary(
            plaintextBytes = plaintextBytes,
            encryptedBytes = encryptedBytes,
            sha256Hex = digest.digest().toHex(),
            chunkCount = chunkIndex.toInt()
        )
    }

    /**
     * Decrypts a chunked AES-256-GCM stream, verifying every chunk's authentication tag,
     * chunk index AAD, and final exact plaintext byte count.
     */
    fun decryptStream(
        input: InputStream,
        output: OutputStream?,
        key: SecretKey,
        onProgress: (bytesWritten: Long) -> Unit = {}
    ): StreamDecryptSummary {
        val dataIn = DataInputStream(BufferedInputStream(input, 64 * 1024))
        val header = ByteArray(MAGIC_HEADER.size + 4 + IV_LENGTH_BYTES)
        dataIn.readFully(header)

        val magic = header.copyOfRange(0, MAGIC_HEADER.size)
        if (!magic.contentEquals(MAGIC_HEADER)) {
            throw IOException("Invalid or corrupted vault file header.")
        }
        val chunkSize = ByteBuffer.wrap(header, MAGIC_HEADER.size, 4).int
        if (chunkSize <= 0 || chunkSize > 8 * 1024 * 1024) {
            throw IOException("Corrupted vault chunk size: $chunkSize")
        }
        val baseIv = header.copyOfRange(MAGIC_HEADER.size + 4, header.size)
        val bufferedOut = output?.let { BufferedOutputStream(it, 64 * 1024) }
        val digest = MessageDigest.getInstance("SHA-256")

        var plaintextBytes = 0L
        var chunkIndex = 0L
        var sawEndMarker = false

        while (true) {
            val cipherLen = try {
                dataIn.readInt()
            } catch (_: EOFException) {
                throw IOException("Vault file appears truncated before end marker.")
            }
            if (cipherLen == 0) {
                val recordedLength = dataIn.readLong()
                if (recordedLength != plaintextBytes) {
                    throw IOException("Vault integrity check failed: expected $recordedLength bytes, got $plaintextBytes.")
                }
                sawEndMarker = true
                break
            }
            if (cipherLen < 16 || cipherLen > chunkSize + 1024) {
                throw IOException("Corrupted encrypted chunk length: $cipherLen")
            }

            val ciphertext = ByteArray(cipherLen)
            dataIn.readFully(ciphertext)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, deriveChunkIv(baseIv, chunkIndex)))
            cipher.updateAAD(buildChunkAad(header, chunkIndex))
            val plain = cipher.doFinal(ciphertext)

            digest.update(plain)
            bufferedOut?.write(plain)
            plaintextBytes += plain.size
            chunkIndex++
            onProgress(plaintextBytes)
        }

        if (!sawEndMarker) {
            throw IOException("Vault file missing authenticated end marker.")
        }
        bufferedOut?.flush()
        return StreamDecryptSummary(
            plaintextBytes = plaintextBytes,
            sha256Hex = digest.digest().toHex()
        )
    }

    private fun readFullChunk(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n == -1) break
            total += n
        }
        return total
    }

    private fun buildChunkHeader(chunkSize: Int, baseIv: ByteArray): ByteArray {
        return ByteBuffer.allocate(MAGIC_HEADER.size + 4 + baseIv.size)
            .put(MAGIC_HEADER)
            .putInt(chunkSize)
            .put(baseIv)
            .array()
    }

    private fun deriveChunkIv(baseIv: ByteArray, chunkIndex: Long): ByteArray {
        val iv = baseIv.copyOf()
        val indexBytes = ByteBuffer.allocate(8).putLong(chunkIndex).array()
        val offset = iv.size - 8
        for (i in 0 until 8) {
            iv[offset + i] = (iv[offset + i].toInt() xor indexBytes[i].toInt()).toByte()
        }
        return iv
    }

    private fun buildChunkAad(header: ByteArray, chunkIndex: Long): ByteArray {
        return ByteBuffer.allocate(header.size + 8)
            .put(header)
            .putLong(chunkIndex)
            .array()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
