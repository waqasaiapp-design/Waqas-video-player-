package com.example.ui.screens.share

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.share.ShareCategory
import com.example.share.ShareSubScreen
import com.example.share.ShareViewModel
import com.example.share.formatTransferSize

@Composable
fun ShareRootScreen(
    viewModel: ShareViewModel,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val peers by viewModel.peers.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanningPeers.collectAsStateWithLifecycle()
    val isAdvertising by viewModel.isAdvertising.collectAsStateWithLifecycle()
    val isServerRunning by viewModel.engine.isServerRunning.collectAsStateWithLifecycle()
    val wifiDirectStatus by viewModel.wifiDirectStatus.collectAsStateWithLifecycle()
    val nearbyStatus by viewModel.nearbyStatus.collectAsStateWithLifecycle()
    val bluetoothStatus by viewModel.bluetoothStatus.collectAsStateWithLifecycle()
    val activeTransfers by viewModel.activeTransfers.collectAsStateWithLifecycle()
    val incomingOffer by viewModel.incomingOffer.collectAsStateWithLifecycle()
    val completedBatch by viewModel.completedBatch.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val webState by viewModel.webShareState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    val nearbyPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.toTypedArray()
    }

    val checkCameraPerm = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    var hasCameraPerm by remember { mutableStateOf(checkCameraPerm()) }

    val nearbyPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshLocalIp()
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
    }

    // SAF Multi-file picker (documents, APKs, arbitrary files)
    val pickAnyFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            viewModel.addSafFiles(uris)
        }
    }

    // SAF Entire folder picker
    val pickFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.addSafFolder(treeUri)
        }
    }

    // SAF Custom receive destination folder picker
    val pickDestinationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val label = treeUri.lastPathSegment?.substringAfter(':') ?: "Custom Folder"
            viewModel.setCustomDestination(treeUri, label)
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (uiState.subScreen) {
            ShareSubScreen.HOME -> {
                ShareHomeScreen(
                    uiState = uiState,
                    connectedCount = uiState.groupMembers.size,
                    nearbyStatus = nearbyStatus,
                    wifiDirectStatus = wifiDirectStatus,
                    isServerRunning = isServerRunning,
                    onNavigate = { target ->
                        if (target == ShareSubScreen.RECEIVE || target == ShareSubScreen.RADAR) {
                            nearbyPermLauncher.launch(nearbyPermissions)
                        }
                        if (target == ShareSubScreen.QR_SCANNER) {
                            hasCameraPerm = checkCameraPerm()
                        }
                        viewModel.navigate(target)
                    },
                    onOpenShareApps = {
                        viewModel.loadCategory(ShareCategory.APPS)
                        viewModel.navigate(ShareSubScreen.SEND_PICKER)
                    },
                    onCreateGroup = {
                        nearbyPermLauncher.launch(nearbyPermissions)
                        viewModel.createGroup()
                    },
                    onOpenSettings = onOpenSettings
                )
            }
            ShareSubScreen.SEND_PICKER -> {
                ShareSendPickerScreen(
                    uiState = uiState,
                    onBack = { viewModel.goBack() },
                    onSelectCategory = { viewModel.loadCategory(it) },
                    onToggleFile = { viewModel.toggleSelectFile(it) },
                    onClearSelection = { viewModel.clearSelection() },
                    onPickAnyFiles = { pickAnyFilesLauncher.launch(arrayOf("*/*")) },
                    onPickFolder = { pickFolderLauncher.launch(null) },
                    onProceedToSend = {
                        nearbyPermLauncher.launch(nearbyPermissions)
                        viewModel.navigate(ShareSubScreen.RADAR)
                    }
                )
            }
            ShareSubScreen.RECEIVE -> {
                ShareReceiveScreen(
                    uiState = uiState,
                    isServerRunning = isServerRunning,
                    isAdvertising = isAdvertising,
                    nearbyStatus = nearbyStatus,
                    onBack = { viewModel.goBack() },
                    onShowQr = { viewModel.navigate(ShareSubScreen.QR_GENERATOR) },
                    onChooseDestination = { pickDestinationLauncher.launch(null) }
                )
            }
            ShareSubScreen.RADAR -> {
                ShareRadarScreen(
                    uiState = uiState,
                    peers = peers,
                    isScanning = isScanning,
                    wifiDirectStatus = wifiDirectStatus,
                    nearbyStatus = nearbyStatus,
                    bluetoothStatus = bluetoothStatus,
                    onBack = { viewModel.goBack() },
                    onSelectTransport = { viewModel.setTransport(it) },
                    onToggleShake = { viewModel.toggleShakeToConnect(it) },
                    onRescan = {
                        nearbyPermLauncher.launch(nearbyPermissions)
                        viewModel.startRadarScan()
                    },
                    onOpenQrScanner = {
                        hasCameraPerm = checkCameraPerm()
                        viewModel.navigate(ShareSubScreen.QR_SCANNER)
                    },
                    onOpenQrGenerator = { viewModel.navigate(ShareSubScreen.QR_GENERATOR) },
                    onPeerClick = { peer -> viewModel.sendSelectedToPeer(peer) }
                )
            }
            ShareSubScreen.QR_GENERATOR -> {
                ShareQrGeneratorScreen(
                    session = uiState.qrSession,
                    remainingSec = uiState.qrRemainingSec,
                    onBack = { viewModel.goBack() },
                    onRegenerate = { viewModel.generateQrSession(isGroup = uiState.isGroupHost) },
                    onOpenScanner = {
                        hasCameraPerm = checkCameraPerm()
                        viewModel.navigate(ShareSubScreen.QR_SCANNER)
                    }
                )
            }
            ShareSubScreen.QR_SCANNER -> {
                ShareQrScannerScreen(
                    hasCameraPermission = hasCameraPerm,
                    onRequestCameraPermission = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                    onBack = { viewModel.goBack() },
                    onQrDecoded = { raw -> viewModel.onQrCodeScanned(raw) }
                )
            }
            ShareSubScreen.GROUP -> {
                ShareGroupScreen(
                    uiState = uiState,
                    onBack = { viewModel.goBack() },
                    onShowGroupQr = {
                        viewModel.generateQrSession(isGroup = true)
                        viewModel.navigate(ShareSubScreen.QR_GENERATOR)
                    },
                    onPickFiles = { viewModel.navigate(ShareSubScreen.SEND_PICKER) },
                    onSendToAll = { viewModel.sendSelectedToGroup() },
                    onDisconnectMember = { viewModel.disconnectGroupMember(it) }
                )
            }
            ShareSubScreen.TRANSFER_PROGRESS -> {
                ShareTransferProgressScreen(
                    transfers = activeTransfers,
                    onBack = { viewModel.goBack() },
                    onCancelOne = { viewModel.engine.cancelTransfer(it) },
                    onCancelAll = { viewModel.engine.cancelAllActive() }
                )
            }
            ShareSubScreen.TRANSFER_COMPLETE -> {
                ShareTransferCompleteScreen(
                    batch = completedBatch,
                    onDone = { viewModel.navigate(ShareSubScreen.HOME) },
                    onOpenHistory = { viewModel.navigate(ShareSubScreen.HISTORY) }
                )
            }
            ShareSubScreen.HISTORY -> {
                ShareHistoryScreen(
                    history = history,
                    filter = uiState.historyFilter,
                    onBack = { viewModel.goBack() },
                    onFilterChange = { viewModel.setHistoryFilter(it) },
                    onClearHistory = { viewModel.clearHistory() },
                    onDeleteItem = { viewModel.deleteHistoryEntry(it) }
                )
            }
            ShareSubScreen.PHONE_CLONE -> {
                SharePhoneCloneScreen(
                    uiState = uiState,
                    onBack = { viewModel.goBack() },
                    onToggleCategory = { viewModel.toggleCloneCategory(it) },
                    onStartClone = {
                        nearbyPermLauncher.launch(nearbyPermissions)
                        viewModel.startPhoneCloneSelection()
                    }
                )
            }
            ShareSubScreen.CROSS_PLATFORM -> {
                ShareCrossPlatformScreen(
                    uiState = uiState,
                    webState = webState,
                    onBack = { viewModel.goBack() },
                    onStartWebShare = { viewModel.startCrossPlatformWebShare() },
                    onStopWebShare = { viewModel.stopCrossPlatformWebShare() },
                    onPickFiles = { viewModel.navigate(ShareSubScreen.SEND_PICKER) }
                )
            }
        }

        // Mandatory Receiver Approval Dialog (never auto-accept files from strangers!)
        incomingOffer?.let { offer ->
            AlertDialog(
                onDismissRequest = { viewModel.rejectIncomingOffer() },
                title = { Text("Incoming Transfer Request") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "From: ${offer.senderName}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Verification Code: ${offer.verificationCode}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${offer.files.size} file(s) · ${formatTransferSize(offer.totalBytes)}\nSave to: ${uiState.destinationLabel}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = offer.files.take(4).joinToString("\n") { "• ${it.name}" } +
                                if (offer.files.size > 4) "\n…and ${offer.files.size - 4} more" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = { viewModel.acceptIncomingOffer() }) {
                        Text("Accept")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.rejectIncomingOffer() }) {
                        Text("Reject")
                    }
                }
            )
        }

        // Confirm scanned QR pairing dialog before connecting
        uiState.pendingScannedSession?.let { scanned ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissScannedSession() },
                title = { Text(if (scanned.isGroup) "Join Sharing Group?" else "Connect to Device?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = scanned.deviceName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Verify 6-digit code matches the other phone:\n${scanned.verificationCode}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Local endpoint: ${scanned.host}:${scanned.port}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = { viewModel.confirmPairWithScannedSession() }) {
                        Text("Connect & Verify")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissScannedSession() }) {
                        Text("Cancel")
                    }
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        )
    }
}
