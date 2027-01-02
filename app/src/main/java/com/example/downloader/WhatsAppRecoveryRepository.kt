package com.example.downloader

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID

/**
 * Local offline storage & SAF backup engine for WhatsApp & WA Business:
 * - Captures incoming notification messages & detects "This message was deleted" updates.
 * - Mirrors incoming Videos, Photos, Voice Notes (.opus/.ogg/.m4a), and Audio into app-private
 *   storage (`filesDir/whatsapp_recovery/media/`) via SAF or legacy Android 7–10 paths so deleted
 *   files remain playable & restorable inside WAQAS VIDEO PLAYER.
 */
class WhatsAppRecoveryRepository(
    context: Context,
    rootDirOverride: File? = null
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val baseDir = (rootDirOverride ?: File(appContext.filesDir, "whatsapp_recovery")).apply { mkdirs() }
    private val mediaDir = File(baseDir, "media").apply { mkdirs() }
    private val messagesFile = File(baseDir, "messages.json")
    private val mediaIndexFile = File(baseDir, "media_index.json")

    private val lock = Any()
    private val syncMutex = Mutex()

    private val _messages = MutableStateFlow(readMessagesFromDisk())
    val messages: StateFlow<List<WhatsAppCapturedMessage>> = _messages.asStateFlow()

    private val _recoveredMedia = MutableStateFlow(readMediaFromDisk())
    val recoveredMedia: StateFlow<List<WhatsAppRecoveredMedia>> = _recoveredMedia.asStateFlow()

    fun refreshFromDisk() {
        synchronized(lock) {
            _messages.value = readMessagesFromDisk()
            _recoveredMedia.value = readMediaFromDisk()
        }
    }

    fun isNotificationAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(
            appContext.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val expectedComponent = ComponentName(appContext, WhatsAppRecoveryNotificationService::class.java)
        return enabled.split(":").any { entry ->
            ComponentName.unflattenFromString(entry) == expectedComponent ||
                entry.contains(appContext.packageName) && entry.contains(WhatsAppRecoveryNotificationService::class.java.simpleName)
        }
    }

    fun createNotificationAccessSettingsIntent(): Intent {
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun getSavedMediaTreeUri(source: WhatsAppSource): Uri? {
        val raw = prefs.getString(mediaTreeKey(source), null).orEmpty()
        if (raw.isBlank()) return null
        val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val persisted = appContext.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == parsed && perm.isReadPermission
        }
        return if (persisted) parsed else null
    }

    fun getConnectedMediaSources(): Set<WhatsAppSource> {
        return WhatsAppSource.entries.filter { getSavedMediaTreeUri(it) != null }.toSet()
    }

    fun saveMediaTreePermission(source: WhatsAppSource, uri: Uri): Boolean {
        return runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            prefs.edit().putString(mediaTreeKey(source), uri.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun createOpenMediaFolderIntent(source: WhatsAppSource): Intent {
        val relPath = when (source) {
            WhatsAppSource.WHATSAPP -> "Android/media/com.whatsapp/WhatsApp/Media"
            WhatsAppSource.BUSINESS -> "Android/media/com.whatsapp.w4b/WhatsApp Business/Media"
        }
        val initialUri = Uri.parse(
            "content://com.android.externalstorage.documents/document/${Uri.encode("primary:$relPath")}"
        )
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }
    }

    fun recordIncomingNotification(
        sourcePackage: String,
        sender: String,
        conversationTitle: String,
        text: String,
        timestampMs: Long,
        notificationKey: String = ""
    ): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return false
        val cleanSender = sender.trim()
        val cleanConv = conversationTitle.trim()

        // 1. Check if this notification is a deletion notice ("This message was deleted" etc.)
        if (WhatsAppRecoveryParser.isDeletionNoticeText(cleanText)) {
            return markLatestMessageDeleted(
                sourcePackage = sourcePackage,
                sender = cleanSender,
                conversationTitle = cleanConv,
                deletedAtMs = timestampMs
            )
        }

        // 2. Skip summary/ongoing/system texts
        if (WhatsAppRecoveryParser.isIgnoredNotificationText(cleanText)) return false

        val sourceLabel = WhatsAppRecoveryParser.sourceDisplayNameForPackage(sourcePackage)
        synchronized(lock) {
            val current = readMessagesFromDisk().toMutableList()
            val candidateIdentity = (cleanConv.ifBlank { cleanSender }).lowercase(Locale.US)
            // Deduplicate identical notification re-posts within a 60-second window
            val duplicate = current.any { existing ->
                existing.sourcePackage == sourcePackage &&
                    existing.chatIdentity == candidateIdentity &&
                    existing.text == cleanText &&
                    kotlin.math.abs(existing.timestampMs - timestampMs) <= 60_000L
            }
            if (duplicate) return false

            current.add(
                0,
                WhatsAppCapturedMessage(
                    id = UUID.randomUUID().toString(),
                    sourcePackage = sourcePackage,
                    sourceLabel = sourceLabel,
                    sender = cleanSender.ifBlank { sourceLabel },
                    conversationTitle = cleanConv,
                    text = cleanText,
                    timestampMs = timestampMs,
                    isDeleted = false,
                    notificationKey = notificationKey
                )
            )
            val trimmed = if (current.size > MAX_SAVED_MESSAGES) current.take(MAX_SAVED_MESSAGES) else current
            writeMessagesToDisk(trimmed)
            _messages.value = trimmed
            return true
        }
    }

    fun markLatestMessageDeleted(
        sourcePackage: String,
        sender: String,
        conversationTitle: String,
        deletedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val targetChat = (conversationTitle.ifBlank { sender }).trim().lowercase(Locale.US)
        val targetSender = sender.trim().lowercase(Locale.US)
        synchronized(lock) {
            val current = readMessagesFromDisk().toMutableList()
            val idx = current.indexOfFirst { msg ->
                !msg.isDeleted &&
                    msg.sourcePackage == sourcePackage &&
                    (
                        (targetChat.isNotEmpty() && msg.chatIdentity == targetChat) ||
                            (targetSender.isNotEmpty() && msg.sender.trim().lowercase(Locale.US) == targetSender)
                        )
            }
            if (idx >= 0) {
                current[idx] = current[idx].copy(isDeleted = true, deletedAtMs = deletedAtMs)
                writeMessagesToDisk(current)
                _messages.value = current
                return true
            }
            // Even if we didn't catch the original text before deletion, record a notice row so user knows
            val fallbackLabel = WhatsAppRecoveryParser.sourceDisplayNameForPackage(sourcePackage)
            val recentNotice = current.any {
                it.isDeleted &&
                    it.sourcePackage == sourcePackage &&
                    it.chatIdentity == targetChat &&
                    kotlin.math.abs(it.timestampMs - deletedAtMs) <= 30_000L
            }
            if (recentNotice) return false
            current.add(
                0,
                WhatsAppCapturedMessage(
                    id = UUID.randomUUID().toString(),
                    sourcePackage = sourcePackage,
                    sourceLabel = fallbackLabel,
                    sender = sender.ifBlank { fallbackLabel },
                    conversationTitle = conversationTitle,
                    text = "A message was deleted before it could be captured in notifications.",
                    timestampMs = deletedAtMs,
                    isDeleted = true,
                    deletedAtMs = deletedAtMs
                )
            )
            val trimmed = if (current.size > MAX_SAVED_MESSAGES) current.take(MAX_SAVED_MESSAGES) else current
            writeMessagesToDisk(trimmed)
            _messages.value = trimmed
            return true
        }
    }

    fun deleteMessage(id: String) {
        synchronized(lock) {
            val updated = readMessagesFromDisk().filterNot { it.id == id }
            writeMessagesToDisk(updated)
            _messages.value = updated
        }
    }

    fun clearAllMessages() {
        synchronized(lock) {
            writeMessagesToDisk(emptyList())
            _messages.value = emptyList()
        }
    }

    fun getBackupFile(entry: WhatsAppRecoveredMedia): File = File(mediaDir, entry.backupFileName)

    fun getShareUri(entry: WhatsAppRecoveredMedia): Uri {
        val file = getBackupFile(entry)
        return FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
    }

    fun deleteRecoveredMedia(id: String) {
        synchronized(lock) {
            val current = readMediaFromDisk()
            val target = current.firstOrNull { it.id == id }
            if (target != null) {
                runCatching { getBackupFile(target).delete() }
            }
            val updated = current.filterNot { it.id == id }
            writeMediaToDisk(updated)
            _recoveredMedia.value = updated
        }
    }

    fun clearRecoveredMediaByTypes(types: Set<RecoveryMediaType>) {
        synchronized(lock) {
            val current = readMediaFromDisk()
            current.filter { it.mediaType in types }.forEach { item ->
                runCatching { getBackupFile(item).delete() }
            }
            val updated = current.filterNot { it.mediaType in types }
            writeMediaToDisk(updated)
            _recoveredMedia.value = updated
        }
    }

    /**
     * Scans connected WhatsApp / WA Business Media folders (via SAF or legacy paths on Android 7–10),
     * copies new videos/photos/voice notes/audio into private app storage, and detects previously
     * backed-up files that have since been deleted by the sender in WhatsApp.
     */
    suspend fun syncMediaBackup(
        maxFilesPerSync: Int = 80,
        legacyMediaRootsOverride: Map<WhatsAppSource, File>? = null
    ): RecoverySyncResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val connected = if (legacyMediaRootsOverride != null) {
                legacyMediaRootsOverride.keys
            } else {
                getConnectedMediaSources()
            }
            var hasLegacyRoot = false
            val discoveredSources = mutableListOf<DiscoveredSourceFile>()
            val scannedSources = mutableSetOf<WhatsAppSource>()

            for (source in WhatsAppSource.entries) {
                val overrideRoot = legacyMediaRootsOverride?.get(source)
                if (overrideRoot != null && overrideRoot.isDirectory && overrideRoot.canRead()) {
                    hasLegacyRoot = true
                    scannedSources.add(source)
                    scanLegacyMediaRoot(overrideRoot, source, discoveredSources)
                    continue
                }

                val treeUri = getSavedMediaTreeUri(source)
                if (treeUri != null) {
                    scannedSources.add(source)
                    scanSafMediaTree(treeUri, source, discoveredSources)
                }

                val legacyDirs = getLegacyMediaRoots(source)
                if (legacyDirs.isNotEmpty()) {
                    hasLegacyRoot = true
                    scannedSources.add(source)
                    legacyDirs.forEach { dir ->
                        scanLegacyMediaRoot(dir, source, discoveredSources)
                    }
                }
            }

            // Sort newest first so fresh incoming messages/voice notes are always backed up immediately
            val newestFirst = discoveredSources
                .distinctBy { it.sourceKey }
                .sortedByDescending { it.lastModifiedMs }
            val liveKeys = newestFirst.map { it.sourceKey }.toHashSet()

            var newlyBackedUp = 0
            var skippedOversized = 0
            var storageCapReached = false

            val currentList = synchronized(lock) { readMediaFromDisk().toMutableList() }
            val existingByKey = currentList.associateBy { it.sourceKey }.toMutableMap()
            var totalStorageBytes = currentList.sumOf {
                val f = File(mediaDir, it.backupFileName)
                if (f.exists()) f.length() else 0L
            }

            // Backup new media items
            for (candidate in newestFirst) {
                if (newlyBackedUp >= maxFilesPerSync) break
                if (candidate.sourceKey in existingByKey) continue
                if (candidate.sizeBytes <= 0L) continue
                if (candidate.sizeBytes > MAX_SINGLE_FILE_BYTES) {
                    skippedOversized++
                    continue
                }
                if (totalStorageBytes + candidate.sizeBytes > MAX_TOTAL_BACKUP_BYTES) {
                    storageCapReached = true
                    break
                }

                val safeOrigName = WhatsAppRecoveryParser.buildSafeFileName(candidate.fileName, candidate.mediaType)
                val backupName = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}_$safeOrigName"
                val destFile = File(mediaDir, backupName)
                val copiedBytes = copySourceToFile(candidate.uri, destFile)
                if (copiedBytes > 0L) {
                    val newEntry = WhatsAppRecoveredMedia(
                        id = UUID.randomUUID().toString(),
                        source = candidate.source,
                        mediaType = candidate.mediaType,
                        originalName = safeOrigName,
                        backupFileName = backupName,
                        mimeType = candidate.mimeType,
                        sizeBytes = copiedBytes,
                        capturedAtMs = System.currentTimeMillis(),
                        sourceLastModifiedMs = candidate.lastModifiedMs,
                        sourceKey = candidate.sourceKey,
                        wasDeletedFromSource = false
                    )
                    currentList.add(0, newEntry)
                    existingByKey[candidate.sourceKey] = newEntry
                    totalStorageBytes += copiedBytes
                    newlyBackedUp++
                } else {
                    runCatching { destFile.delete() }
                }
            }

            // Detect files that disappeared from WhatsApp's folder ("Delete for everyone")
            var newlyMarkedDeleted = 0
            val now = System.currentTimeMillis()
            if (scannedSources.isNotEmpty()) {
                for (i in currentList.indices) {
                    val entry = currentList[i]
                    if (entry.source in scannedSources &&
                        !entry.wasDeletedFromSource &&
                        entry.sourceKey !in liveKeys
                    ) {
                        currentList[i] = entry.copy(
                            wasDeletedFromSource = true,
                            deletedDetectedAtMs = now
                        )
                        newlyMarkedDeleted++
                    }
                }
            }

            val finalList = currentList
                .filter { File(mediaDir, it.backupFileName).exists() }
                .sortedWith(
                    compareByDescending<WhatsAppRecoveredMedia> { it.wasDeletedFromSource }
                        .thenByDescending { it.sourceLastModifiedMs }
                        .thenByDescending { it.capturedAtMs }
                )

            if (newlyBackedUp > 0 || newlyMarkedDeleted > 0 || finalList.size != currentList.size) {
                synchronized(lock) {
                    writeMediaToDisk(finalList)
                    _recoveredMedia.value = finalList
                }
            } else {
                _recoveredMedia.value = finalList
            }

            RecoverySyncResult(
                newlyBackedUp = newlyBackedUp,
                newlyMarkedDeleted = newlyMarkedDeleted,
                totalBackedUp = finalList.size,
                skippedOversized = skippedOversized,
                storageCapReached = storageCapReached,
                connectedMediaSources = connected,
                needsMediaFolderPermission = connected.isEmpty() && !hasLegacyRoot
            )
        }
    }

    /**
     * Exports a backed-up video, photo, voice note, or audio file into the public Gallery / Music library.
     */
    suspend fun saveRecoveredToPublicGallery(entry: WhatsAppRecoveredMedia): Result<SavedStatusResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val backupFile = getBackupFile(entry)
                if (!backupFile.exists()) throw IOException("Backup file is missing.")
                val prefix = if (entry.source == WhatsAppSource.BUSINESS) "WA_Biz_" else "WA_"
                val targetName = if (entry.originalName.startsWith("WA_", ignoreCase = true)) {
                    entry.originalName
                } else {
                    "$prefix${entry.originalName}"
                }

                val (relDir, kind) = when (entry.mediaType) {
                    RecoveryMediaType.VIDEO -> "Movies/WAQAS Recovered/" to MediaKind.VIDEO
                    RecoveryMediaType.PHOTO -> "Pictures/WAQAS Recovered/" to MediaKind.PHOTO
                    RecoveryMediaType.VOICE, RecoveryMediaType.AUDIO -> "Music/WAQAS Voice Notes/" to MediaKind.AUDIO
                }

                val savedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val collection = when (entry.mediaType) {
                        RecoveryMediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        RecoveryMediaType.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        RecoveryMediaType.VOICE, RecoveryMediaType.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, targetName)
                        put(MediaStore.MediaColumns.MIME_TYPE, entry.mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val outUri = appContext.contentResolver.insert(collection, values)
                        ?: throw IOException("Could not create file in Gallery/Music.")
                    try {
                        FileInputStream(backupFile).use { input ->
                            appContext.contentResolver.openOutputStream(outUri)?.use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                            } ?: throw IOException("Unable to write output stream.")
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        values.put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                        appContext.contentResolver.update(outUri, values, null, null)
                        runCatching {
                            appContext.contentResolver.notifyChange(outUri, null)
                            appContext.contentResolver.notifyChange(collection, null)
                        }
                        outUri
                    } catch (e: Throwable) {
                        runCatching { appContext.contentResolver.delete(outUri, null, null) }
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val rootDir = Environment.getExternalStoragePublicDirectory(
                        when (entry.mediaType) {
                            RecoveryMediaType.VIDEO -> Environment.DIRECTORY_MOVIES
                            RecoveryMediaType.PHOTO -> Environment.DIRECTORY_PICTURES
                            RecoveryMediaType.VOICE, RecoveryMediaType.AUDIO -> Environment.DIRECTORY_MUSIC
                        }
                    )
                    val folderName = when (entry.mediaType) {
                        RecoveryMediaType.VOICE, RecoveryMediaType.AUDIO -> "WAQAS Voice Notes"
                        else -> "WAQAS Recovered"
                    }
                    val destDir = File(rootDir, folderName).apply { mkdirs() }
                    val destFile = resolveUniqueFile(destDir, targetName)
                    backupFile.copyTo(destFile, overwrite = false)
                    runCatching {
                        MediaScannerConnection.scanFile(
                            appContext,
                            arrayOf(destFile.absolutePath),
                            arrayOf(entry.mimeType),
                            null
                        )
                    }
                    Uri.fromFile(destFile)
                }

                synchronized(lock) {
                    val updated = readMediaFromDisk().map {
                        if (it.id == entry.id) it.copy(isSavedToGallery = true) else it
                    }
                    writeMediaToDisk(updated)
                    _recoveredMedia.value = updated
                }

                SavedStatusResult(
                    uri = savedUri,
                    mimeType = entry.mimeType,
                    fileName = targetName,
                    displayPath = "$relDir$targetName",
                    kind = kind
                )
            }
        }

    private fun scanSafMediaTree(
        treeUri: Uri,
        source: WhatsAppSource,
        out: MutableList<DiscoveredSourceFile>
    ) {
        runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val queue = ArrayDeque<Triple<String, String, Int>>()
            val rootTail = rootDocId.substringAfterLast('/').substringAfterLast(':')
            queue.add(Triple(rootDocId, rootTail, 0))
            var visited = 0
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )

            while (queue.isNotEmpty() && visited < MAX_SAF_FOLDERS_PER_SYNC) {
                val (docId, folderHint, depth) = queue.removeFirst()
                visited++
                if (depth > 5) continue

                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                runCatching {
                    appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                        while (cursor.moveToNext()) {
                            if (idIdx < 0 || nameIdx < 0) continue
                            val childId = cursor.getString(idIdx).orEmpty()
                            val childName = cursor.getString(nameIdx).orEmpty()
                            val rawMime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""

                            if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (WhatsAppRecoveryParser.isPrivateOrSentFolder(childName)) continue
                                val lower = childName.lowercase(Locale.US)
                                val belongsToOther = when (source) {
                                    WhatsAppSource.WHATSAPP -> lower.contains("w4b") || lower.contains("business")
                                    WhatsAppSource.BUSINESS -> lower == "com.whatsapp"
                                }
                                if (belongsToOther) continue

                                val shouldDescend = lower == "android" ||
                                    lower == "media" ||
                                    lower == "com.whatsapp" ||
                                    lower == "com.whatsapp.w4b" ||
                                    lower == "whatsapp" ||
                                    lower == "whatsapp business" ||
                                    WhatsAppRecoveryParser.shouldBackupSubfolder(childName) ||
                                    (folderHint.lowercase(Locale.US).contains("voice note") &&
                                        WhatsAppRecoveryParser.isDateSubfolder(childName))

                                if (shouldDescend) {
                                    val nextHint = if (WhatsAppRecoveryParser.shouldBackupSubfolder(childName)) {
                                        childName
                                    } else {
                                        folderHint
                                    }
                                    queue.add(Triple(childId, nextHint, depth + 1))
                                }
                            } else if (WhatsAppRecoveryParser.shouldBackupSubfolder(folderHint)) {
                                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                                val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                                val mediaType = WhatsAppRecoveryParser.inferRecoveryMediaType(childName, rawMime, folderHint)
                                    ?: continue
                                if (size <= 0L) continue
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                                val mime = WhatsAppRecoveryParser.resolveRecoveryMimeType(childName, rawMime, mediaType)
                                val sourceKey = WhatsAppRecoveryParser.buildSourceKey(source, folderHint, childName, size)
                                out.add(
                                    DiscoveredSourceFile(
                                        source = source,
                                        mediaType = mediaType,
                                        uri = docUri,
                                        fileName = childName,
                                        mimeType = mime,
                                        sizeBytes = size,
                                        lastModifiedMs = mod,
                                        sourceKey = sourceKey
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun getLegacyMediaRoots(source: WhatsAppSource): List<File> {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory() ?: return emptyList()
        val paths = when (source) {
            WhatsAppSource.WHATSAPP -> listOf(
                "Android/media/com.whatsapp/WhatsApp/Media",
                "WhatsApp/Media"
            )
            WhatsAppSource.BUSINESS -> listOf(
                "Android/media/com.whatsapp.w4b/WhatsApp Business/Media",
                "WhatsApp Business/Media"
            )
        }
        return paths.map { File(root, it) }.filter { it.exists() && it.isDirectory && it.canRead() }
    }

    private fun scanLegacyMediaRoot(
        mediaRoot: File,
        source: WhatsAppSource,
        out: MutableList<DiscoveredSourceFile>
    ) {
        val children = mediaRoot.listFiles() ?: return
        for (dir in children) {
            if (!dir.isDirectory || !WhatsAppRecoveryParser.shouldBackupSubfolder(dir.name)) continue
            val folderHint = dir.name
            val lower = folderHint.lowercase(Locale.US)
            val filesToCheck = mutableListOf<File>()
            if (lower.contains("voice note")) {
                dir.listFiles()?.forEach { sub ->
                    if (sub.isDirectory && WhatsAppRecoveryParser.isDateSubfolder(sub.name)) {
                        sub.listFiles()?.filter { it.isFile }?.let { filesToCheck.addAll(it) }
                    } else if (sub.isFile) {
                        filesToCheck.add(sub)
                    }
                }
            } else {
                dir.listFiles()?.filter { it.isFile }?.let { filesToCheck.addAll(it) }
            }

            for (file in filesToCheck) {
                if (file.length() <= 0L) continue
                val mediaType = WhatsAppRecoveryParser.inferRecoveryMediaType(file.name, null, folderHint)
                    ?: continue
                val mime = WhatsAppRecoveryParser.resolveRecoveryMimeType(file.name, null, mediaType)
                val sourceKey = WhatsAppRecoveryParser.buildSourceKey(source, folderHint, file.name, file.length())
                out.add(
                    DiscoveredSourceFile(
                        source = source,
                        mediaType = mediaType,
                        uri = Uri.fromFile(file),
                        fileName = file.name,
                        mimeType = mime,
                        sizeBytes = file.length(),
                        lastModifiedMs = file.lastModified(),
                        sourceKey = sourceKey
                    )
                )
            }
        }
    }

    private fun copySourceToFile(uri: Uri, dest: File): Long {
        return runCatching {
            val stream = if (uri.scheme.equals("file", ignoreCase = true)) {
                FileInputStream(File(uri.path ?: return 0L))
            } else {
                appContext.contentResolver.openInputStream(uri) ?: return 0L
            }
            var total = 0L
            stream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        total += read
                    }
                }
            }
            total
        }.getOrDefault(0L)
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 1
        while (i < 10_000) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun mediaTreeKey(source: WhatsAppSource): String =
        "wa_recovery_media_tree_${source.name.lowercase(Locale.US)}"

    private fun readMessagesFromDisk(): List<WhatsAppCapturedMessage> {
        if (!messagesFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(messagesFile.readText(Charsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        WhatsAppCapturedMessage(
                            id = o.optString("id"),
                            sourcePackage = o.optString("sourcePackage", WhatsAppSource.WHATSAPP.packageName),
                            sourceLabel = o.optString("sourceLabel", WhatsAppSource.WHATSAPP.shortLabel),
                            sender = o.optString("sender"),
                            conversationTitle = o.optString("conversationTitle"),
                            text = o.optString("text"),
                            timestampMs = o.optLong("timestampMs"),
                            isDeleted = o.optBoolean("isDeleted", false),
                            deletedAtMs = o.optLong("deletedAtMs", 0L),
                            notificationKey = o.optString("notificationKey")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeMessagesToDisk(items: List<WhatsAppCapturedMessage>) {
        val arr = JSONArray()
        items.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("sourcePackage", m.sourcePackage)
                    put("sourceLabel", m.sourceLabel)
                    put("sender", m.sender)
                    put("conversationTitle", m.conversationTitle)
                    put("text", m.text)
                    put("timestampMs", m.timestampMs)
                    put("isDeleted", m.isDeleted)
                    put("deletedAtMs", m.deletedAtMs)
                    put("notificationKey", m.notificationKey)
                }
            )
        }
        writeAtomically(messagesFile, arr.toString())
    }

    private fun readMediaFromDisk(): List<WhatsAppRecoveredMedia> {
        if (!mediaIndexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(mediaIndexFile.readText(Charsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val src = runCatching { WhatsAppSource.valueOf(o.optString("source")) }
                        .getOrDefault(WhatsAppSource.WHATSAPP)
                    val type = runCatching { RecoveryMediaType.valueOf(o.optString("mediaType")) }
                        .getOrDefault(RecoveryMediaType.VIDEO)
                    add(
                        WhatsAppRecoveredMedia(
                            id = o.optString("id"),
                            source = src,
                            mediaType = type,
                            originalName = o.optString("originalName"),
                            backupFileName = o.optString("backupFileName"),
                            mimeType = o.optString("mimeType"),
                            sizeBytes = o.optLong("sizeBytes"),
                            capturedAtMs = o.optLong("capturedAtMs"),
                            sourceLastModifiedMs = o.optLong("sourceLastModifiedMs"),
                            sourceKey = o.optString("sourceKey"),
                            wasDeletedFromSource = o.optBoolean("wasDeletedFromSource", false),
                            deletedDetectedAtMs = o.optLong("deletedDetectedAtMs", 0L),
                            isSavedToGallery = o.optBoolean("isSavedToGallery", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeMediaToDisk(items: List<WhatsAppRecoveredMedia>) {
        val arr = JSONArray()
        items.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("source", m.source.name)
                    put("mediaType", m.mediaType.name)
                    put("originalName", m.originalName)
                    put("backupFileName", m.backupFileName)
                    put("mimeType", m.mimeType)
                    put("sizeBytes", m.sizeBytes)
                    put("capturedAtMs", m.capturedAtMs)
                    put("sourceLastModifiedMs", m.sourceLastModifiedMs)
                    put("sourceKey", m.sourceKey)
                    put("wasDeletedFromSource", m.wasDeletedFromSource)
                    put("deletedDetectedAtMs", m.deletedDetectedAtMs)
                    put("isSavedToGallery", m.isSavedToGallery)
                }
            )
        }
        writeAtomically(mediaIndexFile, arr.toString())
    }

    private fun writeAtomically(target: File, content: String) {
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private data class DiscoveredSourceFile(
        val source: WhatsAppSource,
        val mediaType: RecoveryMediaType,
        val uri: Uri,
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val sourceKey: String
    )

    companion object {
        private const val PREFS_NAME = "waqas_whatsapp_recovery_prefs"
        private const val MAX_SAVED_MESSAGES = 800
        private const val MAX_SAF_FOLDERS_PER_SYNC = 120
        private const val MAX_SINGLE_FILE_BYTES = 150L * 1024L * 1024L // 150 MB safety cap per video
        private const val MAX_TOTAL_BACKUP_BYTES = 2L * 1024L * 1024L * 1024L // 2 GB total cap

        @Volatile
        private var sharedInstance: WhatsAppRecoveryRepository? = null

        fun getInstance(context: Context): WhatsAppRecoveryRepository {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: WhatsAppRecoveryRepository(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }
    }
}
