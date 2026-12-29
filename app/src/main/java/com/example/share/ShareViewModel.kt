package com.example.share

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.db.AppDao
import com.example.data.db.TransferHistoryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ShareUiState(
    val subScreen: ShareSubScreen = ShareSubScreen.HOME,
    val selectedCategory: ShareCategory = ShareCategory.VIDEOS,
    val selectedFiles: List<ShareableFile> = emptyList(),
    val pickerFiles: List<ShareableFile> = emptyList(),
    val isLoadingPicker: Boolean = false,
    val selectedTransport: ConnectionTransport = ConnectionTransport.AUTO,
    val shakeToConnectEnabled: Boolean = false,
    val localIp: String = "0.0.0.0",
    val deviceName: String = ShareDeviceIdentity.defaultDeviceName,
    val destinationLabel: String = "Downloads/WaqasShare",
    val qrSession: QrPairingSession? = null,
    val qrRemainingSec: Long = 0L,
    val pendingScannedSession: QrPairingSession? = null,
    val isGroupHost: Boolean = false,
    val groupName: String = "${ShareDeviceIdentity.defaultDeviceName} Group",
    val groupMembers: List<ConnectedGroupMember> = emptyList(),
    val cloneCategories: List<CloneCategorySummary> = emptyList(),
    val isScanningClone: Boolean = false,
    val statusMessage: String? = null,
    val historyFilter: TransferDirection? = null,
    val sendAfterPairPeer: DiscoveredPeer? = null
) {
    val selectedTotalBytes: Long get() = selectedFiles.sumOf { it.sizeBytes }
}

class ShareViewModel(
    private val app: Application,
    private val dao: AppDao
) : ViewModel() {

    val fileHelper = ShareFileProviderHelper(app)
    val discovery = DiscoveryManager(app)
    val engine = ChunkedTransferEngine(app) { item ->
        viewModelScope.launch {
            dao.insertTransferHistory(
                TransferHistoryEntity(
                    transferId = item.transferId,
                    direction = item.direction.name,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    sizeBytes = item.sizeBytes,
                    transferredBytes = item.transferredBytes,
                    peerName = item.peerName,
                    transport = item.transport.label,
                    status = item.status.name,
                    sha256 = item.sha256,
                    savedPath = item.savedPath,
                    speedBytesPerSec = item.speedBytesPerSec
                )
            )
        }
    }
    val webServer = CrossPlatformWebServer(app) { discovery.getLocalIpAddress() }

    private val _uiState = MutableStateFlow(ShareUiState())
    val uiState: StateFlow<ShareUiState> = _uiState.asStateFlow()

    val peers: StateFlow<List<DiscoveredPeer>> = discovery.peers
    val isScanningPeers: StateFlow<Boolean> = discovery.isScanning
    val isAdvertising: StateFlow<Boolean> = discovery.isAdvertising
    val wifiDirectStatus: StateFlow<String> = discovery.wifiDirectStatus
    val nearbyStatus: StateFlow<String> = discovery.nearbyStatus
    val bluetoothStatus: StateFlow<String> = discovery.bluetoothStatus

    val activeTransfers: StateFlow<List<TransferItemState>> = engine.activeTransfers
    val incomingOffer: StateFlow<IncomingOffer?> = engine.incomingOffer
    val completedBatch: StateFlow<List<TransferItemState>> = engine.completedBatch
    val webShareState: StateFlow<WebShareState> = webServer.state

    val history: StateFlow<List<TransferHistoryEntity>> = dao.observeTransferHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var qrTimerJob: Job? = null

    init {
        engine.setOnPeerConnected { peer ->
            discovery.upsertPeer(peer)
            _uiState.update { state ->
                val exists = state.groupMembers.any { it.peer.id == peer.id || (peer.host != null && it.peer.host == peer.host) }
                if (exists) state else state.copy(groupMembers = state.groupMembers + ConnectedGroupMember(peer))
            }
        }
        discovery.onShakeDetected = {
            if (_uiState.value.shakeToConnectEnabled) {
                refreshLocalIp()
                discovery.startDiscovery(_uiState.value.deviceName, _uiState.value.selectedTransport)
                showMessage("Shake detected! Scanning nearby devices…")
            }
        }
        viewModelScope.launch {
            completedBatch.collect { batch ->
                if (batch.isNotEmpty() && _uiState.value.subScreen == ShareSubScreen.TRANSFER_PROGRESS) {
                    _uiState.update { it.copy(subScreen = ShareSubScreen.TRANSFER_COMPLETE) }
                }
            }
        }
    }

    fun navigate(screen: ShareSubScreen) {
        refreshLocalIp()
        _uiState.update { it.copy(subScreen = screen) }
        when (screen) {
            ShareSubScreen.SEND_PICKER -> loadCategory(_uiState.value.selectedCategory)
            ShareSubScreen.RECEIVE -> {
                engine.startServer()
                discovery.startAdvertising(_uiState.value.deviceName, engine.serverPort)
            }
            ShareSubScreen.RADAR -> {
                engine.startServer()
                discovery.startAdvertising(_uiState.value.deviceName, engine.serverPort)
                discovery.startDiscovery(_uiState.value.deviceName, _uiState.value.selectedTransport)
            }
            ShareSubScreen.QR_GENERATOR -> {
                if (_uiState.value.qrSession == null || _uiState.value.qrSession!!.isExpired()) {
                    generateQrSession(isGroup = _uiState.value.isGroupHost)
                }
            }
            ShareSubScreen.PHONE_CLONE -> scanPhoneCloneSummary()
            ShareSubScreen.CROSS_PLATFORM -> webServer.updateFiles(_uiState.value.selectedFiles)
            else -> Unit
        }
    }

    fun goBack(): Boolean {
        val current = _uiState.value.subScreen
        if (current == ShareSubScreen.HOME) return false
        if (current == ShareSubScreen.QR_SCANNER || current == ShareSubScreen.RADAR) {
            discovery.stopDiscovery()
        }
        _uiState.update { it.copy(subScreen = ShareSubScreen.HOME, pendingScannedSession = null) }
        return true
    }

    fun refreshLocalIp() {
        viewModelScope.launch {
            val ip = withContext(Dispatchers.IO) {
                discovery.getLocalIpAddress()
            }
            _uiState.update { it.copy(localIp = ip) }
        }
    }

    fun setTransport(transport: ConnectionTransport) {
        _uiState.update { it.copy(selectedTransport = transport) }
        if (_uiState.value.subScreen == ShareSubScreen.RADAR) {
            discovery.startDiscovery(_uiState.value.deviceName, transport)
        }
    }

    fun toggleShakeToConnect(enabled: Boolean) {
        _uiState.update { it.copy(shakeToConnectEnabled = enabled) }
        discovery.setShakeEnabled(enabled)
        if (enabled) showMessage("Shake to Connect enabled — shake your phone to scan")
    }

    fun loadCategory(category: ShareCategory) {
        _uiState.update { it.copy(selectedCategory = category, isLoadingPicker = true) }
        viewModelScope.launch {
            val list = when (category) {
                ShareCategory.VIDEOS -> fileHelper.scanVideos()
                ShareCategory.PHOTOS -> fileHelper.scanPhotos()
                ShareCategory.MUSIC -> fileHelper.scanMusic()
                ShareCategory.APPS -> fileHelper.scanInstalledApps()
                ShareCategory.DOCUMENTS -> fileHelper.scanDocumentsAndApks()
                ShareCategory.FOLDERS -> _uiState.value.selectedFiles.filter { it.category == ShareCategory.FOLDERS }
            }
            _uiState.update { it.copy(pickerFiles = list, isLoadingPicker = false) }
        }
    }

    fun toggleSelectFile(file: ShareableFile) {
        _uiState.update { state ->
            val exists = state.selectedFiles.any { it.id == file.id }
            val updated = if (exists) {
                state.selectedFiles.filterNot { it.id == file.id }
            } else {
                state.selectedFiles + file
            }
            webServer.updateFiles(updated)
            state.copy(selectedFiles = updated)
        }
    }

    fun clearSelection() {
        webServer.updateFiles(emptyList())
        _uiState.update { it.copy(selectedFiles = emptyList()) }
    }

    fun addSafFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val resolved = fileHelper.resolveSafUris(uris)
            _uiState.update { state ->
                val merged = (state.selectedFiles + resolved).distinctBy { it.uriString }
                webServer.updateFiles(merged)
                state.copy(selectedFiles = merged)
            }
            showMessage("Added ${resolved.size} file(s)")
        }
    }

    fun addSafFolder(treeUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPicker = true) }
            val files = fileHelper.resolveFolderTree(treeUri)
            _uiState.update { state ->
                val merged = (state.selectedFiles + files).distinctBy { it.uriString }
                webServer.updateFiles(merged)
                state.copy(
                    selectedFiles = merged,
                    pickerFiles = files,
                    selectedCategory = ShareCategory.FOLDERS,
                    isLoadingPicker = false
                )
            }
            showMessage("Added ${files.size} file(s) from folder")
        }
    }

    fun setCustomDestination(treeUri: Uri, label: String) {
        engine.customDestinationTreeUri = treeUri
        _uiState.update { it.copy(destinationLabel = label) }
        showMessage("Destination set: $label")
    }

    fun startRadarScan() {
        refreshLocalIp()
        engine.startServer()
        discovery.startAdvertising(_uiState.value.deviceName, engine.serverPort)
        discovery.startDiscovery(_uiState.value.deviceName, _uiState.value.selectedTransport)
    }

    fun stopRadarScan() {
        discovery.stopDiscovery()
        discovery.stopAdvertising()
    }

    fun generateQrSession(isGroup: Boolean = false) {
        engine.startServer()
        val ip = discovery.getLocalIpAddress()
        val session = ShareQrCodec.createPairingSession(
            deviceName = _uiState.value.deviceName,
            host = ip,
            port = engine.serverPort,
            isGroup = isGroup,
            groupName = if (isGroup) _uiState.value.groupName else ""
        )
        engine.rotatePairingToken(session.token)
        _uiState.update {
            it.copy(
                localIp = ip,
                qrSession = session,
                qrRemainingSec = session.remainingSec(),
                isGroupHost = isGroup
            )
        }
        startQrExpiryTicker(session)
    }

    private fun startQrExpiryTicker(session: QrPairingSession) {
        qrTimerJob?.cancel()
        qrTimerJob = viewModelScope.launch {
            while (true) {
                val rem = session.remainingSec()
                _uiState.update { it.copy(qrRemainingSec = rem) }
                if (rem <= 0L) break
                delay(1000L)
            }
        }
    }

    fun onQrCodeScanned(raw: String) {
        if (_uiState.value.pendingScannedSession != null) return
        ShareQrCodec.parsePairingSession(raw)
            .onSuccess { session ->
                _uiState.update { it.copy(pendingScannedSession = session) }
            }
            .onFailure { err ->
                showMessage(err.localizedMessage ?: "Invalid QR code")
            }
    }

    fun dismissScannedSession() {
        _uiState.update { it.copy(pendingScannedSession = null) }
    }

    fun confirmPairWithScannedSession() {
        val session = _uiState.value.pendingScannedSession ?: return
        _uiState.update { it.copy(pendingScannedSession = null) }
        viewModelScope.launch {
            engine.startServer()
            engine.joinPeerSession(session)
                .onSuccess { peer ->
                    discovery.upsertPeer(peer)
                    _uiState.update { state ->
                        val members = if (state.groupMembers.any { it.peer.id == peer.id }) {
                            state.groupMembers
                        } else {
                            state.groupMembers + ConnectedGroupMember(peer)
                        }
                        state.copy(
                            groupMembers = members,
                            isGroupHost = false,
                            subScreen = if (state.selectedFiles.isNotEmpty()) ShareSubScreen.RADAR else ShareSubScreen.GROUP
                        )
                    }
                    if (_uiState.value.selectedFiles.isNotEmpty()) {
                        sendSelectedToPeer(peer)
                    } else {
                        showMessage("Connected & verified with ${peer.name}")
                    }
                }
                .onFailure { err ->
                    showMessage("Could not connect: ${err.localizedMessage ?: "ensure both phones share the same Wi-Fi/Hotspot"}")
                }
        }
    }

    fun createGroup() {
        engine.startServer()
        discovery.startAdvertising(_uiState.value.deviceName, engine.serverPort)
        _uiState.update { it.copy(isGroupHost = true, subScreen = ShareSubScreen.GROUP) }
        generateQrSession(isGroup = true)
    }

    fun disconnectGroupMember(peerId: String) {
        _uiState.update { state ->
            state.copy(groupMembers = state.groupMembers.filterNot { it.peer.id == peerId })
        }
    }

    fun sendSelectedToPeer(peer: DiscoveredPeer) {
        val files = _uiState.value.selectedFiles
        if (files.isEmpty()) {
            showMessage("Select files first")
            navigate(ShareSubScreen.SEND_PICKER)
            return
        }
        if (peer.host.isNullOrBlank()) {
            showMessage("Pair via QR Code or local Wi-Fi/Hotspot so direct IP transfer can start.")
            return
        }
        engine.clearCompletedBatch()
        _uiState.update { it.copy(subScreen = ShareSubScreen.TRANSFER_PROGRESS) }
        viewModelScope.launch {
            engine.sendFilesToPeer(peer, files)
        }
    }

    fun sendSelectedToGroup() {
        val files = _uiState.value.selectedFiles
        val members = _uiState.value.groupMembers.map { it.peer }.filter { !it.host.isNullOrBlank() }
        if (files.isEmpty()) {
            showMessage("Select files to share with the group")
            navigate(ShareSubScreen.SEND_PICKER)
            return
        }
        if (members.isEmpty()) {
            showMessage("No connected devices yet. Share the group QR code to invite phones.")
            return
        }
        engine.clearCompletedBatch()
        _uiState.update { it.copy(subScreen = ShareSubScreen.TRANSFER_PROGRESS) }
        members.forEach { peer ->
            viewModelScope.launch {
                engine.sendFilesToPeer(peer, files)
            }
        }
    }

    fun acceptIncomingOffer() {
        val offer = incomingOffer.value ?: return
        engine.respondToIncomingOffer(offer.batchId, true)
        engine.clearCompletedBatch()
        _uiState.update { it.copy(subScreen = ShareSubScreen.TRANSFER_PROGRESS) }
    }

    fun rejectIncomingOffer() {
        val offer = incomingOffer.value ?: return
        engine.respondToIncomingOffer(offer.batchId, false)
    }

    fun scanPhoneCloneSummary() {
        _uiState.update { it.copy(isScanningClone = true) }
        viewModelScope.launch {
            val vids = fileHelper.scanVideos()
            val imgs = fileHelper.scanPhotos()
            val music = fileHelper.scanMusic()
            val docs = fileHelper.scanDocumentsAndApks()
            val apps = fileHelper.scanInstalledApps()
            val summaries = listOf(
                CloneCategorySummary(ShareCategory.PHOTOS, "Photos", imgs.size, imgs.sumOf { it.sizeBytes }),
                CloneCategorySummary(ShareCategory.VIDEOS, "Videos", vids.size, vids.sumOf { it.sizeBytes }),
                CloneCategorySummary(ShareCategory.MUSIC, "Music", music.size, music.sumOf { it.sizeBytes }),
                CloneCategorySummary(ShareCategory.DOCUMENTS, "Documents & APKs", docs.size, docs.sumOf { it.sizeBytes }),
                CloneCategorySummary(ShareCategory.APPS, "Apps (APK)", apps.size, apps.sumOf { it.sizeBytes })
            )
            _uiState.update { it.copy(cloneCategories = summaries, isScanningClone = false) }
        }
    }

    fun toggleCloneCategory(cat: ShareCategory) {
        _uiState.update { state ->
            state.copy(
                cloneCategories = state.cloneCategories.map {
                    if (it.category == cat) it.copy(selected = !it.selected) else it
                }
            )
        }
    }

    fun startPhoneCloneSelection() {
        val selectedCats = _uiState.value.cloneCategories.filter { it.selected }.map { it.category }.toSet()
        if (selectedCats.isEmpty()) {
            showMessage("Select at least one category to clone")
            return
        }
        viewModelScope.launch {
            val collected = mutableListOf<ShareableFile>()
            if (ShareCategory.PHOTOS in selectedCats) collected.addAll(fileHelper.scanPhotos())
            if (ShareCategory.VIDEOS in selectedCats) collected.addAll(fileHelper.scanVideos())
            if (ShareCategory.MUSIC in selectedCats) collected.addAll(fileHelper.scanMusic())
            if (ShareCategory.DOCUMENTS in selectedCats) collected.addAll(fileHelper.scanDocumentsAndApks())
            if (ShareCategory.APPS in selectedCats) collected.addAll(fileHelper.scanInstalledApps())
            webServer.updateFiles(collected)
            _uiState.update {
                it.copy(
                    selectedFiles = collected,
                    subScreen = ShareSubScreen.RADAR
                )
            }
            startRadarScan()
            showMessage("Ready to clone ${collected.size} item(s). Select the target phone or scan QR.")
        }
    }

    fun startCrossPlatformWebShare() {
        refreshLocalIp()
        webServer.start(_uiState.value.selectedFiles)
        showMessage("Local Wi-Fi Web Share started")
    }

    fun stopCrossPlatformWebShare() {
        webServer.stop()
        showMessage("Local Web Share stopped")
    }

    fun setHistoryFilter(direction: TransferDirection?) {
        _uiState.update { it.copy(historyFilter = direction) }
    }

    fun deleteHistoryEntry(id: Long) {
        viewModelScope.launch { dao.deleteTransferHistory(id) }
    }

    fun clearHistory() {
        viewModelScope.launch {
            dao.clearTransferHistory()
            showMessage("Transfer history cleared")
        }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        qrTimerJob?.cancel()
        webServer.stop()
        discovery.release()
        engine.stopServer()
        super.onCleared()
    }

    class Factory(
        private val app: Application,
        private val dao: AppDao
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ShareViewModel(app, dao) as T
        }
    }
}
