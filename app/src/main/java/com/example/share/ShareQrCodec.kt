package com.example.share

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject

/**
 * Real offline ZXing QR Code encoder and CameraX YUV frame decoder.
 * Pairing payloads automatically expire after [DEFAULT_TTL_MS].
 */
object ShareQrCodec {
    private const val PROTOCOL_VERSION = 1
    const val DEFAULT_TTL_MS = 5 * 60 * 1000L // 5 minutes

    fun createPairingSession(
        deviceName: String,
        host: String,
        port: Int,
        isGroup: Boolean = false,
        groupName: String = "",
        ttlMs: Long = DEFAULT_TTL_MS
    ): QrPairingSession {
        val sessionId = ShareCrypto.generateShortId()
        val token = ShareCrypto.generatePairingToken()
        val code = ShareCrypto.deriveVerificationCode(token, sessionId)
        val expiresAt = System.currentTimeMillis() + ttlMs
        val json = JSONObject().apply {
            put("app", "WAQAS_SHARE")
            put("v", PROTOCOL_VERSION)
            put("id", sessionId)
            put("name", deviceName)
            put("ip", host)
            put("port", port)
            put("tok", token)
            put("sas", code)
            put("exp", expiresAt)
            put("grp", isGroup)
            if (groupName.isNotBlank()) put("gname", groupName)
        }.toString()
        return QrPairingSession(
            sessionId = sessionId,
            deviceName = deviceName,
            host = host,
            port = port,
            token = token,
            verificationCode = code,
            expiresAtMs = expiresAt,
            isGroup = isGroup,
            groupName = groupName,
            rawPayload = json
        )
    }

    fun parsePairingSession(raw: String): Result<QrPairingSession> {
        return runCatching {
            val trimmed = raw.trim()
            val obj = JSONObject(trimmed)
            require(obj.optString("app") == "WAQAS_SHARE") { "Not a Waqas Share QR code" }
            val expiresAt = obj.getLong("exp")
            require(System.currentTimeMillis() < expiresAt) { "This QR code has expired. Generate a new one on the other phone." }
            val host = obj.getString("ip")
            val port = obj.getInt("port")
            require(host.isNotBlank() && port in 1..65535) { "Invalid host or port in QR code" }
            val token = obj.getString("tok")
            val id = obj.getString("id")
            val expectedSas = ShareCrypto.deriveVerificationCode(token, id)
            val providedSas = obj.optString("sas", expectedSas)
            require(ShareCrypto.constantTimeEquals(expectedSas, providedSas)) { "QR verification check failed" }
            QrPairingSession(
                sessionId = id,
                deviceName = obj.optString("name", "Android Device"),
                host = host,
                port = port,
                token = token,
                verificationCode = expectedSas,
                expiresAtMs = expiresAt,
                isGroup = obj.optBoolean("grp", false),
                groupName = obj.optString("gname", ""),
                rawPayload = trimmed
            )
        }
    }

    fun generateQrBitmap(content: String, sizePx: Int = 720): Bitmap? {
        return runCatching {
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 2,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    /**
     * Decodes a QR code directly from a CameraX Y-plane buffer without network or Play Services.
     */
    fun decodeYuvQr(
        yBytes: ByteArray,
        width: Int,
        height: Int
    ): String? {
        return runCatching {
            val source = PlanarYUVLuminanceSource(
                yBytes,
                width,
                height,
                0,
                0,
                width,
                height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            reader.decodeWithState(bitmap).text
        }.getOrNull().also {
            reader.reset()
        }
    }
}
