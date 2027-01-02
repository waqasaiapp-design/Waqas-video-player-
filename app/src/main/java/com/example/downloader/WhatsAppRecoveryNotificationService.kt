package com.example.downloader

import android.app.Notification
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Listens strictly to WhatsApp & WhatsApp Business notifications (only when the user grants
 * Notification Access in Android Settings) to save incoming messages, mark deleted ones,
 * and trigger an immediate throttled backup of newly received videos, photos, and voice notes.
 */
class WhatsAppRecoveryNotificationService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastMediaSyncMs: Long = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg != WhatsAppSource.WHATSAPP.packageName && pkg != WhatsAppSource.BUSINESS.packageName) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val notifKey = sbn.key.orEmpty()

        val repo = WhatsAppRecoveryRepository.getInstance(applicationContext)

        scope.launch {
            // Capture MessagingStyle lines if available (captures multi-line group/chat bursts accurately)
            var capturedAny = false
            val styleMessages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            } else {
                null
            }

            if (!styleMessages.isNullOrEmpty()) {
                for (parcel in styleMessages) {
                    val bundle = parcel as? android.os.Bundle ?: continue
                    val msgText = bundle.getCharSequence("text")?.toString().orEmpty().trim()
                    val msgSender = bundle.getCharSequence("sender")?.toString().orEmpty().trim()
                        .ifBlank { title }
                    val msgTime = bundle.getLong("time", postTime).takeIf { it > 0L } ?: postTime
                    if (msgText.isNotEmpty()) {
                        val saved = repo.recordIncomingNotification(
                            sourcePackage = pkg,
                            sender = msgSender,
                            conversationTitle = conversationTitle,
                            text = msgText,
                            timestampMs = msgTime,
                            notificationKey = notifKey
                        )
                        if (saved) capturedAny = true
                    }
                }
            }

            if (!capturedAny) {
                val chosenText = bigText.ifBlank { text }
                if (chosenText.isNotEmpty()) {
                    repo.recordIncomingNotification(
                        sourcePackage = pkg,
                        sender = title,
                        conversationTitle = conversationTitle,
                        text = chosenText,
                        timestampMs = postTime,
                        notificationKey = notifKey
                    )
                }
            }

            // Trigger throttled media backup so newly received videos, photos, and voice notes
            // are safely copied before the sender can delete them.
            val now = System.currentTimeMillis()
            if (now - lastMediaSyncMs >= MIN_AUTO_SYNC_INTERVAL_MS) {
                lastMediaSyncMs = now
                runCatching { repo.syncMediaBackup(maxFilesPerSync = 25) }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val MIN_AUTO_SYNC_INTERVAL_MS = 12_000L
    }
}
