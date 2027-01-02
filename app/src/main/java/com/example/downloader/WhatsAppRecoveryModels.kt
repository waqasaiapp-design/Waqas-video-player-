package com.example.downloader

import java.util.Locale

enum class WhatsAppSaverSection(val label: String) {
    STATUSES("Statuses"),
    MESSAGES("Messages"),
    MEDIA("Media"),
    VOICE("Voice")
}

enum class RecoveryMediaType(val label: String) {
    VIDEO("Video"),
    PHOTO("Photo"),
    VOICE("Voice"),
    AUDIO("Audio")
}

enum class RecoveryMessageFilter(val label: String) {
    ALL("All"),
    DELETED("Deleted")
}

enum class RecoveryMediaFilter(val label: String) {
    ALL("All"),
    DELETED("Deleted"),
    VIDEOS("Videos"),
    PHOTOS("Photos")
}

data class WhatsAppCapturedMessage(
    val id: String,
    val sourcePackage: String,
    val sourceLabel: String,
    val sender: String,
    val conversationTitle: String,
    val text: String,
    val timestampMs: Long,
    val isDeleted: Boolean = false,
    val deletedAtMs: Long = 0L,
    val notificationKey: String = ""
) {
    val displaySender: String
        get() = when {
            conversationTitle.isNotBlank() && sender.isNotBlank() &&
                !conversationTitle.equals(sender, ignoreCase = true) -> "$sender · $conversationTitle"
            sender.isNotBlank() -> sender
            conversationTitle.isNotBlank() -> conversationTitle
            else -> sourceLabel
        }

    val chatIdentity: String
        get() = (conversationTitle.ifBlank { sender }).trim().lowercase(Locale.US)
}

data class WhatsAppRecoveredMedia(
    val id: String,
    val source: WhatsAppSource,
    val mediaType: RecoveryMediaType,
    val originalName: String,
    val backupFileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val capturedAtMs: Long,
    val sourceLastModifiedMs: Long,
    val sourceKey: String,
    val wasDeletedFromSource: Boolean = false,
    val deletedDetectedAtMs: Long = 0L,
    val isSavedToGallery: Boolean = false
)

data class RecoverySyncResult(
    val newlyBackedUp: Int = 0,
    val newlyMarkedDeleted: Int = 0,
    val totalBackedUp: Int = 0,
    val skippedOversized: Int = 0,
    val storageCapReached: Boolean = false,
    val connectedMediaSources: Set<WhatsAppSource> = emptySet(),
    val needsMediaFolderPermission: Boolean = true
)

object WhatsAppRecoveryParser {

    private val DELETION_PHRASES = listOf(
        "this message was deleted",
        "you deleted this message",
        "this message has been deleted",
        "message was deleted",
        "message deleted",
        "sender deleted this message",
        "یہ پیغام حذف کر دیا گیا",
        "یہ پیغام حذف",
        "آپ نے یہ پیغام حذف",
        "यह संदेश हटाया गया",
        "यह संदेश मिटा दिया गया",
        "تم حذف هذه الرسالة",
        "هذه الرسالة محذوفة",
        "este mensaje fue eliminado",
        "ce message a été supprimé",
        "diese nachricht wurde gelöscht",
        "essa mensagem foi apagada",
        "bu mesaj silindi"
    )

    private val IGNORED_EXACT_OR_CONTAINS = listOf(
        "checking for new messages",
        "checking for messages",
        "backup in progress",
        "restoring media",
        "uploading media",
        "whatsapp web is currently active",
        "sending media",
        "downloading media",
        "incoming voice call",
        "incoming video call",
        "ongoing voice call",
        "ongoing video call",
        "missed voice call",
        "missed video call",
        "ringing"
    )

    private val SUMMARY_REGEX = Regex(
        """^\d+\s+(new\s+)?messages?(\s+from\s+\d+\s+chats?)?$""",
        RegexOption.IGNORE_CASE
    )

    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "3gp", "mov")
    private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")
    private val VOICE_EXTENSIONS = setOf("opus", "ogg", "oga")
    private val AUDIO_EXTENSIONS = setOf("m4a", "aac", "mp3", "wav", "amr", "flac", "wma")

    fun isDeletionNoticeText(rawText: String?): Boolean {
        val text = rawText?.trim()?.lowercase(Locale.US).orEmpty()
        if (text.isEmpty()) return false
        return DELETION_PHRASES.any { text.contains(it) }
    }

    fun isIgnoredNotificationText(rawText: String?): Boolean {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) return true
        val lower = text.lowercase(Locale.US)
        if (SUMMARY_REGEX.matches(lower)) return true
        return IGNORED_EXACT_OR_CONTAINS.any { lower.contains(it) }
    }

    fun inferRecoveryMediaType(
        fileName: String,
        mimeType: String?,
        folderHint: String = ""
    ): RecoveryMediaType? {
        val clean = fileName.trim()
        if (clean.isEmpty() || clean.equals(".nomedia", ignoreCase = true)) return null
        if (clean.startsWith(".") || clean.endsWith(".tmp", ignoreCase = true) || clean.endsWith(".part", ignoreCase = true)) {
            return null
        }

        val hint = folderHint.lowercase(Locale.US)
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = mimeType?.lowercase(Locale.US).orEmpty()

        return when {
            hint.contains("voice note") -> {
                if (ext in VOICE_EXTENSIONS || ext in AUDIO_EXTENSIONS || mime.startsWith("audio/")) {
                    RecoveryMediaType.VOICE
                } else {
                    null
                }
            }
            hint.contains("audio") -> {
                if (ext in VOICE_EXTENSIONS || ext in AUDIO_EXTENSIONS || mime.startsWith("audio/")) {
                    if (ext in VOICE_EXTENSIONS) RecoveryMediaType.VOICE else RecoveryMediaType.AUDIO
                } else {
                    null
                }
            }
            ext in VIDEO_EXTENSIONS -> RecoveryMediaType.VIDEO
            ext in PHOTO_EXTENSIONS -> RecoveryMediaType.PHOTO
            ext in VOICE_EXTENSIONS -> RecoveryMediaType.VOICE
            ext in AUDIO_EXTENSIONS -> RecoveryMediaType.AUDIO
            mime.startsWith("video/") -> RecoveryMediaType.VIDEO
            mime.startsWith("image/") -> RecoveryMediaType.PHOTO
            mime.startsWith("audio/") -> if (mime.contains("ogg") || mime.contains("opus")) RecoveryMediaType.VOICE else RecoveryMediaType.AUDIO
            else -> null
        }
    }

    fun resolveRecoveryMimeType(fileName: String, rawMime: String?, type: RecoveryMediaType): String {
        val mime = rawMime?.trim().orEmpty()
        if (mime.startsWith("video/", ignoreCase = true) ||
            mime.startsWith("image/", ignoreCase = true) ||
            mime.startsWith("audio/", ignoreCase = true)
        ) {
            return mime
        }
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "mov" -> "video/quicktime"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "jpg", "jpeg" -> "image/jpeg"
            "opus" -> "audio/ogg"
            "ogg", "oga" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "amr" -> "audio/amr"
            "flac" -> "audio/flac"
            else -> when (type) {
                RecoveryMediaType.VIDEO -> "video/mp4"
                RecoveryMediaType.PHOTO -> "image/jpeg"
                RecoveryMediaType.VOICE -> "audio/ogg"
                RecoveryMediaType.AUDIO -> "audio/mp4"
            }
        }
    }

    fun buildSafeFileName(originalName: String, type: RecoveryMediaType): String {
        val clean = originalName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val extFallback = when (type) {
            RecoveryMediaType.VIDEO -> "mp4"
            RecoveryMediaType.PHOTO -> "jpg"
            RecoveryMediaType.VOICE -> "opus"
            RecoveryMediaType.AUDIO -> "m4a"
        }
        return clean.ifBlank { "${type.name.lowercase(Locale.US)}_${System.currentTimeMillis()}.$extFallback" }
    }

    fun buildSourceKey(source: WhatsAppSource, relativeFolder: String, fileName: String, sizeBytes: Long): String {
        return "${source.name}|${relativeFolder.trim().lowercase(Locale.US)}|${fileName.trim().lowercase(Locale.US)}|$sizeBytes"
    }

    fun sourceDisplayNameForPackage(pkg: String): String = when (pkg) {
        WhatsAppSource.BUSINESS.packageName -> WhatsAppSource.BUSINESS.shortLabel
        else -> WhatsAppSource.WHATSAPP.shortLabel
    }

    fun shouldBackupSubfolder(folderName: String): Boolean {
        val lower = folderName.trim().lowercase(Locale.US)
        return lower == "whatsapp video" ||
            lower == "whatsapp business video" ||
            lower == "whatsapp images" ||
            lower == "whatsapp business images" ||
            lower == "whatsapp voice notes" ||
            lower == "whatsapp business voice notes" ||
            lower == "whatsapp audio" ||
            lower == "whatsapp business audio"
    }

    fun isDateSubfolder(folderName: String): Boolean {
        val trimmed = folderName.trim()
        return trimmed.length in 5..8 && trimmed.all { it.isDigit() }
    }

    fun isPrivateOrSentFolder(folderName: String): Boolean {
        val lower = folderName.trim().lowercase(Locale.US)
        return lower == "sent" || lower == "private"
    }
}
