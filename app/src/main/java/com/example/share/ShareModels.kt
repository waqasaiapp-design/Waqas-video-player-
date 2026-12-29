package com.example.share

import android.net.Uri
import android.os.Build

enum class ShareSubScreen {
    HOME,
    SEND_PICKER,
    RECEIVE,
    RADAR,
    QR_GENERATOR,
    QR_SCANNER,
    GROUP,
    TRANSFER_PROGRESS,
    TRANSFER_COMPLETE,
    HISTORY,
    PHONE_CLONE,
    CROSS_PLATFORM
}

enum class ShareCategory {
    VIDEOS,
    PHOTOS,
    MUSIC,
    APPS,
    DOCUMENTS,
    FOLDERS
}

enum class ConnectionTransport(val label: String) {
    AUTO("Auto (Best Available)"),
    NEARBY("Nearby Connections"),
    WIFI_DIRECT("Wi-Fi Direct"),
    WIFI_LAN("Wi-Fi LAN / Hotspot"),
    BLUETOOTH("Bluetooth Fallback")
}

enum class TransferDirection {
    SEND,
    RECEIVE
}

enum class TransferStatus {
    QUEUED,
    AWAITING_APPROVAL,
    TRANSFERRING,
    VERIFYING_SHA256,
    PAUSED,
    COMPLETED,
    REJECTED,
    FAILED,
    CANCELLED
}

data class ShareableFile(
    val id: String,
    val uriString: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val category: ShareCategory,
    val relativePath: String = "",
    val thumbnailUri: String? = null,
    val packageName: String? = null,
    val isSplitApk: Boolean = false
) {
    val uri: Uri get() = Uri.parse(uriString)
}

data class DiscoveredPeer(
    val id: String,
    val name: String,
    val transport: ConnectionTransport,
    val host: String? = null,
    val port: Int = 0,
    val endpointId: String? = null,
    val wifiP2pAddress: String? = null,
    val bluetoothAddress: String? = null,
    val isGroupHost: Boolean = false,
    val signalHint: Float = 0.7f,
    val pairingToken: String? = null,
    val verificationCode: String = "",
    val isConnected: Boolean = false,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class TransferItemState(
    val transferId: String,
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val transferredBytes: Long = 0L,
    val direction: TransferDirection,
    val peerId: String,
    val peerName: String,
    val transport: ConnectionTransport,
    val status: TransferStatus = TransferStatus.QUEUED,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val sha256: String = "",
    val verified: Boolean = false,
    val chunkIndex: Int = 0,
    val totalChunks: Int = 0,
    val retryCount: Int = 0,
    val savedPath: String = "",
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (sizeBytes > 0L) (transferredBytes.toFloat() / sizeBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class IncomingFileManifest(
    val fileId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val chunkSize: Int,
    val totalChunks: Int,
    val relativePath: String = ""
)

data class IncomingOffer(
    val batchId: String,
    val senderDeviceId: String,
    val senderName: String,
    val transport: ConnectionTransport,
    val verificationCode: String,
    val files: List<IncomingFileManifest>,
    val totalBytes: Long,
    val remoteHost: String
)

data class QrPairingSession(
    val sessionId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val token: String,
    val verificationCode: String,
    val expiresAtMs: Long,
    val isGroup: Boolean = false,
    val groupName: String = "",
    val rawPayload: String = ""
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
    fun remainingSec(nowMs: Long = System.currentTimeMillis()): Long =
        ((expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L)
}

data class ConnectedGroupMember(
    val peer: DiscoveredPeer,
    val joinedAtMs: Long = System.currentTimeMillis(),
    val progressFraction: Float = 0f,
    val statusText: String = "Connected"
)

data class CloneCategorySummary(
    val category: ShareCategory,
    val label: String,
    val count: Int,
    val totalBytes: Long,
    val selected: Boolean = false
)

data class WebShareState(
    val isRunning: Boolean = false,
    val url: String = "",
    val accessToken: String = "",
    val sharedFileCount: Int = 0,
    val lastUploadStatus: String? = null
)

object ShareDeviceIdentity {
    val defaultDeviceName: String
        get() {
            val m = Build.MANUFACTURER.orEmpty().trim()
            val model = Build.MODEL.orEmpty().trim()
            return when {
                model.startsWith(m, ignoreCase = true) -> model.ifBlank { "Android Device" }
                m.isNotBlank() && model.isNotBlank() -> "${m.replaceFirstChar { it.uppercase() }} $model"
                model.isNotBlank() -> model
                else -> "Android Device"
            }
        }
}

fun formatTransferSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatEta(seconds: Long): String {
    if (seconds < 0L) return "—"
    if (seconds < 60L) return "${seconds}s"
    val m = seconds / 60L
    val s = seconds % 60L
    if (m < 60L) return "${m}m ${s}s"
    val h = m / 60L
    return "${h}h ${m % 60L}m"
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 KB/s"
    return "${formatTransferSize(bytesPerSec)}/s"
}
