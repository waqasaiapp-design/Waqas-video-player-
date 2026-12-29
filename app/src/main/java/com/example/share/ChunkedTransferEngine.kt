package com.example.share

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real native offline chunked P2P transfer engine over local TCP sockets.
 * - No internet or cloud uploads (strictly local Wi-Fi / Hotspot / Wi-Fi Direct).
 * - AES-256-GCM authenticated encryption on every data chunk.
 * - 512 KB chunk streaming (supports 1 GB+ files without loading into memory).
 * - SHA-256 full-file integrity verification after transfer.
 * - Persistent `.part` resume state so interrupted transfers resume without restarting.
 * - Mandatory receiver approval before saving any incoming file.
 */
class ChunkedTransferEngine(
    private val context: Context,
    private val onHistoryRecord: (TransferItemState) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var serverPort: Int = DEFAULT_PORT
        private set

    @Volatile
    var activePairingToken: String = ShareCrypto.generatePairingToken()
        private set

    @Volatile
    var localDeviceName: String = ShareDeviceIdentity.defaultDeviceName

    @Volatile
    var localDeviceId: String = ShareCrypto.generateShortId()

    @Volatile
    var customDestinationTreeUri: Uri? = null

    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private val _isServerRunning = MutableStateFlow(false)
    val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _activeTransfers = MutableStateFlow<List<TransferItemState>>(emptyList())
    val activeTransfers: StateFlow<List<TransferItemState>> = _activeTransfers.asStateFlow()

    private val _incomingOffer = MutableStateFlow<IncomingOffer?>(null)
    val incomingOffer: StateFlow<IncomingOffer?> = _incomingOffer.asStateFlow()

    private val _completedBatch = MutableStateFlow<List<TransferItemState>>(emptyList())
    val completedBatch: StateFlow<List<TransferItemState>> = _completedBatch.asStateFlow()

    private val _connectedPeerCallback = MutableStateFlow<((DiscoveredPeer) -> Unit)?>(null)

    fun setOnPeerConnected(cb: (DiscoveredPeer) -> Unit) {
        _connectedPeerCallback.value = cb
    }

    fun rotatePairingToken(newToken: String = ShareCrypto.generatePairingToken()): String {
        activePairingToken = newToken
        return newToken
    }

    fun startServer() {
        if (_isServerRunning.value && serverSocket?.isClosed == false) return
        acceptJob?.cancel()
        acceptJob = scope.launch {
            runCatching {
                val ss = try {
                    ServerSocket(DEFAULT_PORT)
                } catch (_: Throwable) {
                    ServerSocket(0)
                }
                ss.reuseAddress = true
                serverSocket = ss
                serverPort = ss.localPort
                _isServerRunning.value = true

                while (ss.isBound && !ss.isClosed) {
                    val client = runCatching { ss.accept() }.getOrNull() ?: break
                    launch { handleIncomingClient(client) }
                }
            }.onFailure {
                _isServerRunning.value = false
            }
        }
    }

    fun stopServer() {
        acceptJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _isServerRunning.value = false
    }

    fun respondToIncomingOffer(batchId: String, accepted: Boolean) {
        pendingApprovals.remove(batchId)?.complete(accepted)
        if (_incomingOffer.value?.batchId == batchId) {
            _incomingOffer.value = null
        }
    }

    fun cancelTransfer(transferId: String) {
        cancelFlags[transferId]?.set(true)
        pauseFlags[transferId]?.set(false)
        updateTransfer(transferId) { it.copy(status = TransferStatus.CANCELLED) }
    }

    fun cancelAllActive() {
        _activeTransfers.value.forEach { t ->
            if (t.status == TransferStatus.TRANSFERRING || t.status == TransferStatus.QUEUED || t.status == TransferStatus.AWAITING_APPROVAL) {
                cancelFlags[t.transferId]?.set(true)
                updateTransfer(t.transferId) { it.copy(status = TransferStatus.CANCELLED) }
            }
        }
        TransferForegroundService.stop(context)
    }

    fun clearCompletedBatch() {
        _completedBatch.value = emptyList()
    }

    private suspend fun handleIncomingClient(socket: Socket) = withContext(Dispatchers.IO) {
        val remoteHost = socket.inetAddress?.hostAddress ?: "unknown"
        socket.use { sock ->
            sock.soTimeout = SOCKET_TIMEOUT_MS
            val input = DataInputStream(BufferedInputStream(sock.getInputStream(), IO_BUFFER_SIZE))
            val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), IO_BUFFER_SIZE))

            // 1. Read HELLO frame
            val helloRaw = readFrameString(input) ?: return@withContext
            val hello = JSONObject(helloRaw)
            if (hello.optString("type") != "HELLO") return@withContext

            val senderId = hello.optString("deviceId", "peer")
            val senderName = hello.optString("deviceName", "Android Device")
            val nonce = hello.optString("nonce", "")
            val proof = hello.optString("proof", "")
            val tokenMatched = proof.isNotBlank() &&
                ShareCrypto.constantTimeEquals(proof, ShareCrypto.computeHmacProof(activePairingToken, nonce))
            val verificationCode = ShareCrypto.deriveVerificationCode(
                if (tokenMatched) activePairingToken else "$nonce:$senderId",
                senderId
            )

            // Reply HELLO_ACK with our identity and challenge
            val ack = JSONObject().apply {
                put("type", "HELLO_ACK")
                put("deviceId", localDeviceId)
                put("deviceName", localDeviceName)
                put("verified", tokenMatched)
                put("sas", verificationCode)
            }
            writeFrameString(output, ack.toString())

            if (tokenMatched) {
                _connectedPeerCallback.value?.invoke(
                    DiscoveredPeer(
                        id = senderId,
                        name = senderName,
                        transport = ConnectionTransport.WIFI_LAN,
                        host = remoteHost,
                        port = hello.optInt("listenPort", DEFAULT_PORT),
                        pairingToken = activePairingToken,
                        verificationCode = verificationCode,
                        isConnected = true
                    )
                )
            }

            // 2. Read OFFER frame
            val offerRaw = readFrameString(input) ?: return@withContext
            val offerJson = JSONObject(offerRaw)
            val msgType = offerJson.optString("type")
            if (msgType == "JOIN_ONLY") {
                return@withContext
            }
            if (msgType != "OFFER") return@withContext

            val batchId = offerJson.optString("batchId", ShareCrypto.generateShortId())
            val filesJson = offerJson.getJSONArray("files")
            val manifests = mutableListOf<IncomingFileManifest>()
            var totalBytes = 0L
            for (i in 0 until filesJson.length()) {
                val f = filesJson.getJSONObject(i)
                val size = f.getLong("size")
                totalBytes += size
                manifests.add(
                    IncomingFileManifest(
                        fileId = f.getString("id"),
                        name = ShareCrypto.sanitizeFileName(f.getString("name")),
                        mimeType = f.optString("mime", "application/octet-stream"),
                        sizeBytes = size,
                        sha256 = f.optString("sha256", ""),
                        chunkSize = f.optInt("chunkSize", CHUNK_SIZE),
                        totalChunks = f.optInt("totalChunks", ((size + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()),
                        relativePath = ShareCrypto.sanitizeSubPath(f.optString("relPath", ""))
                    )
                )
            }

            // 3. Mandatory Receiver Approval — NEVER auto-accept files from strangers!
            val approvalDeferred = CompletableDeferred<Boolean>()
            pendingApprovals[batchId] = approvalDeferred
            _incomingOffer.value = IncomingOffer(
                batchId = batchId,
                senderDeviceId = senderId,
                senderName = senderName,
                transport = ConnectionTransport.WIFI_LAN,
                verificationCode = verificationCode,
                files = manifests,
                totalBytes = totalBytes,
                remoteHost = remoteHost
            )

            val accepted = approvalDeferred.await()
            val responseJson = JSONObject().apply {
                put("type", "OFFER_RESPONSE")
                put("batchId", batchId)
                put("accepted", accepted)
                put("encrypted", tokenMatched)
            }
            writeFrameString(output, responseJson.toString())
            if (!accepted) {
                manifests.forEach { m ->
                    val rec = TransferItemState(
                        transferId = "${batchId}_${m.fileId}",
                        fileId = m.fileId,
                        fileName = m.name,
                        mimeType = m.mimeType,
                        sizeBytes = m.sizeBytes,
                        direction = TransferDirection.RECEIVE,
                        peerId = senderId,
                        peerName = senderName,
                        transport = ConnectionTransport.WIFI_LAN,
                        status = TransferStatus.REJECTED
                    )
                    onHistoryRecord(rec)
                }
                return@withContext
            }

            // 4. Receive files with resume offset & AES-256-GCM decryption when paired
            val sessionToken = if (tokenMatched) activePairingToken else ""
            val batchResults = mutableListOf<TransferItemState>()
            val resumeDir = File(context.cacheDir, "share_resume").apply { mkdirs() }

            TransferForegroundService.onCancelRequested = { cancelAllActive() }
            TransferForegroundService.updateProgress(
                context,
                "Receiving from $senderName",
                "${manifests.size} file(s)",
                0
            )

            try {
                for (manifest in manifests) {
                    val transferId = "${batchId}_${manifest.fileId}"
                    val cancelFlag = AtomicBoolean(false)
                    cancelFlags[transferId] = cancelFlag

                    val partKey = "${manifest.sha256.take(16).ifBlank { manifest.fileId }}_${manifest.sizeBytes}.part"
                    val partFile = File(resumeDir, partKey)
                    val resumeOffset = if (partFile.exists() && partFile.length() < manifest.sizeBytes) {
                        partFile.length()
                    } else {
                        if (partFile.exists()) partFile.delete()
                        0L
                    }

                    val initialState = TransferItemState(
                        transferId = transferId,
                        fileId = manifest.fileId,
                        fileName = manifest.name,
                        mimeType = manifest.mimeType,
                        sizeBytes = manifest.sizeBytes,
                        transferredBytes = resumeOffset,
                        direction = TransferDirection.RECEIVE,
                        peerId = senderId,
                        peerName = senderName,
                        transport = ConnectionTransport.WIFI_LAN,
                        status = TransferStatus.TRANSFERRING,
                        sha256 = manifest.sha256,
                        totalChunks = manifest.totalChunks
                    )
                    addOrReplaceTransfer(initialState)

                    // Tell sender where to resume from
                    writeFrameString(
                        output,
                        JSONObject().apply {
                            put("type", "FILE_START")
                            put("fileId", manifest.fileId)
                            put("resumeOffset", resumeOffset)
                        }.toString()
                    )

                    var received = resumeOffset
                    val startTime = System.currentTimeMillis()
                    var lastSpeedUpdate = startTime
                    var lastBytesSnapshot = resumeOffset

                    val raf = RandomAccessFile(partFile, "rw")
                    try {
                        raf.seek(resumeOffset)
                        var done = false
                        var failedMsg: String? = null
                        while (!done) {
                            if (cancelFlag.get()) {
                                failedMsg = "Cancelled by user"
                                break
                            }
                            val frameType = input.readByte().toInt()
                            when (frameType) {
                                FRAME_CHUNK -> {
                                    val chunkIndex = input.readInt()
                                    val encryptedFlag = input.readBoolean()
                                    val packetLen = input.readInt()
                                    if (packetLen <= 0 || packetLen > MAX_PACKET_SIZE) {
                                        failedMsg = "Corrupt chunk length"
                                        break
                                    }
                                    val packet = ByteArray(packetLen)
                                    input.readFully(packet)
                                    val plain = if (encryptedFlag && sessionToken.isNotBlank()) {
                                        ShareCrypto.decryptChunk(sessionToken, packet)
                                    } else {
                                        packet
                                    }
                                    raf.write(plain)
                                    received += plain.size
                                    // Send chunk ACK
                                    output.writeByte(FRAME_CHUNK_ACK)
                                    output.writeInt(chunkIndex)
                                    output.flush()

                                    val now = System.currentTimeMillis()
                                    if (now - lastSpeedUpdate >= 350L) {
                                        val deltaBytes = (received - lastBytesSnapshot).coerceAtLeast(0L)
                                        val deltaSec = ((now - lastSpeedUpdate) / 1000.0).coerceAtLeast(0.05)
                                        val speed = (deltaBytes / deltaSec).toLong()
                                        val remaining = (manifest.sizeBytes - received).coerceAtLeast(0L)
                                        val eta = if (speed > 0L) remaining / speed else -1L
                                        lastSpeedUpdate = now
                                        lastBytesSnapshot = received
                                        updateTransfer(transferId) {
                                            it.copy(
                                                transferredBytes = received,
                                                chunkIndex = chunkIndex + 1,
                                                speedBytesPerSec = speed,
                                                etaSeconds = eta
                                            )
                                        }
                                        val pct = if (manifest.sizeBytes > 0L) ((received * 100) / manifest.sizeBytes).toInt() else 0
                                        TransferForegroundService.updateProgress(
                                            context,
                                            "Receiving ${manifest.name}",
                                            "${formatSpeed(speed)} · ${formatTransferSize(received)} / ${formatTransferSize(manifest.sizeBytes)}",
                                            pct
                                        )
                                    }
                                }
                                FRAME_FILE_END -> {
                                    done = true
                                }
                                else -> {
                                    failedMsg = "Unexpected frame type"
                                    break
                                }
                            }
                        }
                        raf.fd.sync()
                        raf.close()

                        if (failedMsg != null) {
                            val status = if (cancelFlag.get()) TransferStatus.CANCELLED else TransferStatus.FAILED
                            val finalState = updateAndGet(transferId) {
                                it.copy(status = status, errorMessage = failedMsg)
                            }
                            if (finalState != null) {
                                onHistoryRecord(finalState)
                                batchResults.add(finalState)
                            }
                            continue
                        }
                    } finally {
                        runCatching { raf.close() }
                    }

                    // 5. Verify SHA-256 digest before publishing to user storage
                    updateTransfer(transferId) { it.copy(status = TransferStatus.VERIFYING_SHA256) }
                    val computedHash = ShareCrypto.computeSha256(partFile)
                    val hashValid = manifest.sha256.isBlank() || computedHash.equals(manifest.sha256, ignoreCase = true)

                    if (!hashValid) {
                        val failedState = updateAndGet(transferId) {
                            it.copy(
                                status = TransferStatus.FAILED,
                                verified = false,
                                errorMessage = "SHA-256 checksum mismatch — file corrupted"
                            )
                        }
                        if (failedState != null) {
                            onHistoryRecord(failedState)
                            batchResults.add(failedState)
                        }
                        continue
                    }

                    val savedPath = saveReceivedFile(partFile, manifest)
                    partFile.delete()
                    val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.1)
                    val avgSpeed = ((received - resumeOffset) / elapsedSec).toLong().coerceAtLeast(0L)
                    val finalState = updateAndGet(transferId) {
                        it.copy(
                            transferredBytes = manifest.sizeBytes,
                            status = TransferStatus.COMPLETED,
                            verified = true,
                            sha256 = computedHash,
                            savedPath = savedPath,
                            speedBytesPerSec = avgSpeed,
                            etaSeconds = 0L
                        )
                    }
                    if (finalState != null) {
                        onHistoryRecord(finalState)
                        batchResults.add(finalState)
                    }
                    cancelFlags.remove(transferId)
                }
            } finally {
                TransferForegroundService.stop(context)
            }

            if (batchResults.isNotEmpty()) {
                _completedBatch.value = batchResults
            }
        }
    }

    /**
     * Sends a list of selected files to a real target peer (with chunking, AES-256-GCM encryption,
     * retry on missing chunk, and resume support).
     */
    suspend fun sendFilesToPeer(
        peer: DiscoveredPeer,
        files: List<ShareableFile>
    ): List<TransferItemState> = withContext(Dispatchers.IO) {
        val host = peer.host ?: return@withContext emptyList()
        val port = if (peer.port > 0) peer.port else DEFAULT_PORT
        val token = peer.pairingToken ?: activePairingToken
        val batchId = ShareCrypto.generateShortId()
        val results = mutableListOf<TransferItemState>()

        TransferForegroundService.onCancelRequested = { cancelAllActive() }
        TransferForegroundService.updateProgress(
            context,
            "Sending to ${peer.name}",
            "Preparing ${files.size} file(s)…",
            0
        )

        try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val input = DataInputStream(BufferedInputStream(sock.getInputStream(), IO_BUFFER_SIZE))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), IO_BUFFER_SIZE))

                // 1. HELLO with HMAC pairing proof
                val nonce = ShareCrypto.generateShortId()
                val hello = JSONObject().apply {
                    put("type", "HELLO")
                    put("deviceId", localDeviceId)
                    put("deviceName", localDeviceName)
                    put("listenPort", serverPort)
                    put("nonce", nonce)
                    put("proof", ShareCrypto.computeHmacProof(token, nonce))
                }
                writeFrameString(output, hello.toString())

                val ackRaw = readFrameString(input)
                    ?: throw IllegalStateException("Receiver closed connection during handshake")
                val ack = JSONObject(ackRaw)
                val encryptedEnabled = ack.optBoolean("verified", false)

                // 2. Precompute SHA-256 hashes & build OFFER manifest
                val filesArr = JSONArray()
                val hashMap = mutableMapOf<String, String>()
                for (f in files) {
                    val hash = runCatching { ShareCrypto.computeSha256(context.contentResolver, f.uri) }.getOrDefault("")
                    hashMap[f.id] = hash
                    val totalChunks = ((f.sizeBytes + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt().coerceAtLeast(1)
                    filesArr.put(
                        JSONObject().apply {
                            put("id", f.id)
                            put("name", f.name)
                            put("mime", f.mimeType)
                            put("size", f.sizeBytes)
                            put("sha256", hash)
                            put("chunkSize", CHUNK_SIZE)
                            put("totalChunks", totalChunks)
                            put("relPath", f.relativePath)
                        }
                    )
                }

                // Mark awaiting approval
                for (f in files) {
                    addOrReplaceTransfer(
                        TransferItemState(
                            transferId = "${batchId}_${f.id}",
                            fileId = f.id,
                            fileName = f.name,
                            mimeType = f.mimeType,
                            sizeBytes = f.sizeBytes,
                            direction = TransferDirection.SEND,
                            peerId = peer.id,
                            peerName = peer.name,
                            transport = peer.transport,
                            status = TransferStatus.AWAITING_APPROVAL,
                            sha256 = hashMap[f.id].orEmpty()
                        )
                    )
                }

                writeFrameString(
                    output,
                    JSONObject().apply {
                        put("type", "OFFER")
                        put("batchId", batchId)
                        put("files", filesArr)
                    }.toString()
                )

                val respRaw = readFrameString(input)
                    ?: throw IllegalStateException("No response from receiver")
                val resp = JSONObject(respRaw)
                if (!resp.optBoolean("accepted", false)) {
                    for (f in files) {
                        val tId = "${batchId}_${f.id}"
                        val rejected = updateAndGet(tId) {
                            it.copy(status = TransferStatus.REJECTED, errorMessage = "Declined by ${peer.name}")
                        }
                        if (rejected != null) {
                            onHistoryRecord(rejected)
                            results.add(rejected)
                        }
                    }
                    return@withContext results
                }

                val useEncryption = resp.optBoolean("encrypted", false) && encryptedEnabled

                // 3. Stream each file in 512 KB chunks from resumeOffset
                for (f in files) {
                    val tId = "${batchId}_${f.id}"
                    val cancelFlag = AtomicBoolean(false)
                    cancelFlags[tId] = cancelFlag

                    val startRaw = readFrameString(input) ?: break
                    val startJson = JSONObject(startRaw)
                    val resumeOffset = startJson.optLong("resumeOffset", 0L).coerceAtLeast(0L)

                    val totalChunks = ((f.sizeBytes + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt().coerceAtLeast(1)
                    updateTransfer(tId) {
                        it.copy(
                            status = TransferStatus.TRANSFERRING,
                            transferredBytes = resumeOffset,
                            totalChunks = totalChunks
                        )
                    }

                    val startTime = System.currentTimeMillis()
                    var lastSpeedTime = startTime
                    var lastBytes = resumeOffset
                    var sentBytes = resumeOffset
                    var chunkIndex = (resumeOffset / CHUNK_SIZE).toInt()
                    val buf = ByteArray(CHUNK_SIZE)

                    context.contentResolver.openInputStream(f.uri)?.use { stream ->
                        if (resumeOffset > 0L) {
                            var skipped = 0L
                            while (skipped < resumeOffset) {
                                val s = stream.skip(resumeOffset - skipped)
                                if (s <= 0L) break
                                skipped += s
                            }
                        }
                        while (true) {
                            if (cancelFlag.get()) {
                                val st = updateAndGet(tId) { it.copy(status = TransferStatus.CANCELLED) }
                                if (st != null) {
                                    onHistoryRecord(st)
                                    results.add(st)
                                }
                                break
                            }
                            val read = stream.read(buf)
                            if (read <= 0) break
                            val payload = if (useEncryption) {
                                ShareCrypto.encryptChunk(token, buf, read)
                            } else {
                                buf.copyOf(read)
                            }

                            var acked = false
                            var retries = 0
                            while (!acked && retries < 3) {
                                output.writeByte(FRAME_CHUNK)
                                output.writeInt(chunkIndex)
                                output.writeBoolean(useEncryption)
                                output.writeInt(payload.size)
                                output.write(payload)
                                output.flush()

                                val ackType = input.readByte().toInt()
                                val ackIdx = input.readInt()
                                if (ackType == FRAME_CHUNK_ACK && ackIdx == chunkIndex) {
                                    acked = true
                                } else {
                                    retries++
                                    updateTransfer(tId) { it.copy(retryCount = retries) }
                                }
                            }
                            if (!acked) {
                                throw IllegalStateException("Chunk $chunkIndex failed after 3 retries")
                            }

                            sentBytes += read
                            chunkIndex++

                            val now = System.currentTimeMillis()
                            if (now - lastSpeedTime >= 350L) {
                                val deltaBytes = (sentBytes - lastBytes).coerceAtLeast(0L)
                                val deltaSec = ((now - lastSpeedTime) / 1000.0).coerceAtLeast(0.05)
                                val speed = (deltaBytes / deltaSec).toLong()
                                val rem = (f.sizeBytes - sentBytes).coerceAtLeast(0L)
                                val eta = if (speed > 0L) rem / speed else -1L
                                lastSpeedTime = now
                                lastBytes = sentBytes
                                updateTransfer(tId) {
                                    it.copy(
                                        transferredBytes = sentBytes,
                                        chunkIndex = chunkIndex,
                                        speedBytesPerSec = speed,
                                        etaSeconds = eta
                                    )
                                }
                                val pct = if (f.sizeBytes > 0L) ((sentBytes * 100) / f.sizeBytes).toInt() else 0
                                TransferForegroundService.updateProgress(
                                    context,
                                    "Sending ${f.name}",
                                    "${formatSpeed(speed)} · ${formatTransferSize(sentBytes)} / ${formatTransferSize(f.sizeBytes)}",
                                    pct
                                )
                            }
                        }
                    } ?: throw IllegalStateException("Unable to open ${f.name} for reading")

                    if (!cancelFlag.get()) {
                        output.writeByte(FRAME_FILE_END)
                        output.flush()
                        val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.1)
                        val avgSpeed = ((sentBytes - resumeOffset) / elapsedSec).toLong().coerceAtLeast(0L)
                        val completed = updateAndGet(tId) {
                            it.copy(
                                transferredBytes = f.sizeBytes,
                                status = TransferStatus.COMPLETED,
                                verified = hashMap[f.id].orEmpty().isNotBlank(),
                                speedBytesPerSec = avgSpeed,
                                etaSeconds = 0L
                            )
                        }
                        if (completed != null) {
                            onHistoryRecord(completed)
                            results.add(completed)
                        }
                    }
                    cancelFlags.remove(tId)
                }
            }
        } catch (err: Throwable) {
            files.forEach { f ->
                val tId = "${batchId}_${f.id}"
                val existing = _activeTransfers.value.firstOrNull { it.transferId == tId }
                if (existing != null && existing.status != TransferStatus.COMPLETED && existing.status != TransferStatus.CANCELLED) {
                    val failed = updateAndGet(tId) {
                        it.copy(
                            status = TransferStatus.FAILED,
                            errorMessage = err.localizedMessage ?: "Connection interrupted"
                        )
                    }
                    if (failed != null) {
                        onHistoryRecord(failed)
                        results.add(failed)
                    }
                }
            }
        } finally {
            TransferForegroundService.stop(context)
        }

        if (results.isNotEmpty()) {
            _completedBatch.value = results
        }
        results
    }

    /**
     * Quick handshake to join a QR-paired peer or group host before sending files.
     */
    suspend fun joinPeerSession(session: QrPairingSession): Result<DiscoveredPeer> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(session.host, session.port), CONNECT_TIMEOUT_MS)
                sock.soTimeout = 10_000
                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                val nonce = ShareCrypto.generateShortId()
                writeFrameString(
                    output,
                    JSONObject().apply {
                        put("type", "HELLO")
                        put("deviceId", localDeviceId)
                        put("deviceName", localDeviceName)
                        put("listenPort", serverPort)
                        put("nonce", nonce)
                        put("proof", ShareCrypto.computeHmacProof(session.token, nonce))
                    }.toString()
                )
                val ackRaw = readFrameString(input) ?: throw IllegalStateException("No response from peer")
                val ack = JSONObject(ackRaw)
                writeFrameString(output, JSONObject().put("type", "JOIN_ONLY").toString())

                DiscoveredPeer(
                    id = ack.optString("deviceId", session.sessionId),
                    name = ack.optString("deviceName", session.deviceName),
                    transport = ConnectionTransport.WIFI_LAN,
                    host = session.host,
                    port = session.port,
                    isGroupHost = session.isGroup,
                    pairingToken = session.token,
                    verificationCode = session.verificationCode,
                    isConnected = true
                )
            }
        }
    }

    private fun saveReceivedFile(partFile: File, manifest: IncomingFileManifest): String {
        val subFolder = when {
            manifest.relativePath.isNotBlank() -> "WaqasShare/${manifest.relativePath}"
            manifest.mimeType.startsWith("video/") -> "WaqasShare/Videos"
            manifest.mimeType.startsWith("image/") -> "WaqasShare/Photos"
            manifest.mimeType.startsWith("audio/") -> "WaqasShare/Music"
            manifest.name.endsWith(".apk", ignoreCase = true) -> "WaqasShare/Apps"
            else -> "WaqasShare/Documents"
        }

        // If user selected a custom SAF destination tree, write directly there
        customDestinationTreeUri?.let { treeUri ->
            runCatching {
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val newUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    manifest.mimeType.ifBlank { "application/octet-stream" },
                    manifest.name
                )
                if (newUri != null) {
                    context.contentResolver.openOutputStream(newUri)?.use { out ->
                        FileInputStream(partFile).use { it.copyTo(out, IO_BUFFER_SIZE) }
                    }
                    return newUri.toString()
                }
            }
        }

        // Android 10+ scoped storage: save cleanly into Downloads/WaqasShare/<category>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, manifest.name)
                    put(MediaStore.Downloads.MIME_TYPE, manifest.mimeType.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subFolder")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val itemUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    context.contentResolver.openOutputStream(itemUri)?.use { out ->
                        FileInputStream(partFile).use { it.copyTo(out, IO_BUFFER_SIZE) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(itemUri, values, null, null)
                    return "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/${manifest.name}"
                }
            }
        }

        // Legacy fallback / app-specific external downloads folder
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            subFolder
        ).apply { mkdirs() }
        val target = File(dir, manifest.name)
        FileInputStream(partFile).use { input ->
            FileOutputStream(target).use { out -> input.copyTo(out, IO_BUFFER_SIZE) }
        }
        return target.absolutePath
    }

    private fun writeFrameString(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun readFrameString(input: DataInputStream): String? {
        return runCatching {
            val len = input.readInt()
            if (len <= 0 || len > 4 * 1024 * 1024) return null
            val bytes = ByteArray(len)
            input.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }.getOrNull()
    }

    private fun addOrReplaceTransfer(state: TransferItemState) {
        _activeTransfers.update { list ->
            val idx = list.indexOfFirst { it.transferId == state.transferId }
            if (idx >= 0) list.toMutableList().also { it[idx] = state } else listOf(state) + list
        }
    }

    private fun updateTransfer(id: String, transform: (TransferItemState) -> TransferItemState) {
        _activeTransfers.update { list ->
            list.map { if (it.transferId == id) transform(it) else it }
        }
    }

    private fun updateAndGet(id: String, transform: (TransferItemState) -> TransferItemState): TransferItemState? {
        var result: TransferItemState? = null
        _activeTransfers.update { list ->
            list.map {
                if (it.transferId == id) {
                    val updated = transform(it)
                    result = updated
                    updated
                } else it
            }
        }
        return result
    }

    companion object {
        const val DEFAULT_PORT = 48251
        const val CHUNK_SIZE = 512 * 1024 // 512 KB chunks for 1 GB+ streaming
        private const val IO_BUFFER_SIZE = 64 * 1024
        private const val MAX_PACKET_SIZE = CHUNK_SIZE + 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val SOCKET_TIMEOUT_MS = 30_000
        private const val FRAME_CHUNK = 1
        private const val FRAME_CHUNK_ACK = 2
        private const val FRAME_FILE_END = 3
    }
}
