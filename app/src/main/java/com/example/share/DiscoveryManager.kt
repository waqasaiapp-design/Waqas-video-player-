package com.example.share

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.math.sqrt

/**
 * Multi-transport real native Android discovery manager:
 * 1. Android NSD (Local Wi-Fi LAN / Hotspot mDNS)
 * 2. Wi-Fi Direct (WifiP2pManager)
 * 3. Google Nearby Connections API (P2P_CLUSTER) when Play Services is available
 * 4. Bluetooth classic device discovery fallback
 * 5. Optional Shake-to-Connect accelerometer trigger
 *
 * NEVER generates fake or simulated peers. Only real discovered devices appear.
 */
class DiscoveryManager(private val context: Context) {

    private val nsdManager: NsdManager? = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiP2pManager: WifiP2pManager? = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var wifiP2pChannel: WifiP2pManager.Channel? = null
    private val sensorManager: SensorManager? = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var p2pReceiverRegistered = false
    private var btReceiverRegistered = false
    private var shakeRegistered = false
    private var lastShakeTimeMs = 0L

    private val _peers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<DiscoveredPeer>> = _peers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _wifiDirectStatus = MutableStateFlow("Idle")
    val wifiDirectStatus: StateFlow<String> = _wifiDirectStatus.asStateFlow()

    private val _nearbyStatus = MutableStateFlow("Ready")
    val nearbyStatus: StateFlow<String> = _nearbyStatus.asStateFlow()

    private val _bluetoothStatus = MutableStateFlow("Idle")
    val bluetoothStatus: StateFlow<String> = _bluetoothStatus.asStateFlow()

    var onShakeDetected: (() -> Unit)? = null

    fun isPlayServicesAvailable(): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    /**
     * Resolves the real local IPv4 address for Wi-Fi / Hotspot / Wi-Fi Direct interfaces.
     */
    fun getLocalIpAddress(): String {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "0.0.0.0"
            var fallback: String? = null
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (name.contains("wlan") || name.contains("ap") || name.contains("p2p") || name.contains("swlan")) {
                            return ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            if (fallback != null) return fallback
        }
        return "0.0.0.0"
    }

    fun startAdvertising(deviceName: String, port: Int) {
        stopAdvertising()
        _isAdvertising.value = true

        // 1. NSD local Wi-Fi registration
        runCatching {
            val info = NsdServiceInfo().apply {
                serviceName = "WaqasShare-${deviceName.take(18)}"
                serviceType = NSD_SERVICE_TYPE
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            registrationListener = listener
            nsdManager?.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }

        // 2. Google Nearby Connections advertising
        if (isPlayServicesAvailable()) {
            runCatching {
                val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
                Nearby.getConnectionsClient(context)
                    .startAdvertising(deviceName, NEARBY_SERVICE_ID, nearbyLifecycleCallback, options)
                    .addOnSuccessListener { _nearbyStatus.value = "Advertising via Nearby" }
                    .addOnFailureListener { _nearbyStatus.value = "Nearby standby (${it.localizedMessage?.take(36) ?: "permission"})" }
            }
        }
    }

    fun stopAdvertising() {
        _isAdvertising.value = false
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null
        if (isPlayServicesAvailable()) {
            runCatching { Nearby.getConnectionsClient(context).stopAdvertising() }
        }
    }

    @SuppressLint("MissingPermission")
    fun startDiscovery(deviceName: String, transport: ConnectionTransport = ConnectionTransport.AUTO) {
        stopDiscovery()
        _isScanning.value = true

        // 1. Android NSD (Wi-Fi LAN / Hotspot)
        if (transport == ConnectionTransport.AUTO || transport == ConnectionTransport.WIFI_LAN) {
            runCatching {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onServiceFound(service: NsdServiceInfo) {
                        if (!service.serviceType.contains("waqasshare")) return
                        if (service.serviceName.contains(deviceName.take(12), ignoreCase = true)) return
                        runCatching {
                            nsdManager?.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    @Suppress("DEPRECATION")
                                    val host = info.host?.hostAddress ?: return
                                    val cleanName = info.serviceName.removePrefix("WaqasShare-").ifBlank { info.serviceName }
                                    upsertPeer(
                                        DiscoveredPeer(
                                            id = "nsd_${host}_${info.port}",
                                            name = cleanName,
                                            transport = ConnectionTransport.WIFI_LAN,
                                            host = host,
                                            port = info.port,
                                            signalHint = 0.85f
                                        )
                                    )
                                }
                            })
                        }
                    }

                    override fun onServiceLost(service: NsdServiceInfo) {
                        val cleanName = service.serviceName.removePrefix("WaqasShare-")
                        _peers.update { list -> list.filterNot { it.name == cleanName && it.transport == ConnectionTransport.WIFI_LAN } }
                    }

                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                }
                discoveryListener = listener
                nsdManager?.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        }

        // 2. Wi-Fi Direct discovery
        if (transport == ConnectionTransport.AUTO || transport == ConnectionTransport.WIFI_DIRECT) {
            startWifiDirectDiscovery()
        }

        // 3. Google Nearby Connections API discovery
        if ((transport == ConnectionTransport.AUTO || transport == ConnectionTransport.NEARBY) && isPlayServicesAvailable()) {
            runCatching {
                val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
                Nearby.getConnectionsClient(context)
                    .startDiscovery(NEARBY_SERVICE_ID, nearbyEndpointCallback, options)
                    .addOnSuccessListener { _nearbyStatus.value = "Scanning via Nearby Connections" }
                    .addOnFailureListener { _nearbyStatus.value = "Nearby unavailable (${it.localizedMessage?.take(36) ?: "check permissions"})" }
            }
        }

        // 4. Bluetooth discovery fallback
        if (transport == ConnectionTransport.BLUETOOTH) {
            startBluetoothDiscovery()
        }
    }

    fun stopDiscovery() {
        _isScanning.value = false
        discoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        if (isPlayServicesAvailable()) {
            runCatching { Nearby.getConnectionsClient(context).stopDiscovery() }
        }
        stopWifiDirectReceiver()
        stopBluetoothReceiver()
    }

    @SuppressLint("MissingPermission")
    private fun startWifiDirectDiscovery() {
        val mgr = wifiP2pManager ?: run {
            _wifiDirectStatus.value = "Wi-Fi Direct not supported"
            return
        }
        if (wifiP2pChannel == null) {
            wifiP2pChannel = mgr.initialize(context, Looper.getMainLooper(), null)
        }
        val ch = wifiP2pChannel ?: return

        if (!p2pReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(p2pReceiver, filter)
                }
                p2pReceiverRegistered = true
            }
        }

        runCatching {
            mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _wifiDirectStatus.value = "Scanning Wi-Fi Direct…"
                }

                override fun onFailure(reason: Int) {
                    _wifiDirectStatus.value = "Wi-Fi Direct idle (code $reason)"
                }
            })
        }
    }

    @SuppressLint("MissingPermission")
    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION) {
                val ch = wifiP2pChannel ?: return
                runCatching {
                    wifiP2pManager?.requestPeers(ch) { peerList ->
                        peerList.deviceList.forEach { d: WifiP2pDevice ->
                            upsertPeer(
                                DiscoveredPeer(
                                    id = "p2p_${d.deviceAddress}",
                                    name = d.deviceName.ifBlank { "Wi-Fi Direct Device" },
                                    transport = ConnectionTransport.WIFI_DIRECT,
                                    wifiP2pAddress = d.deviceAddress,
                                    signalHint = 0.72f
                                )
                            )
                        }
                        if (peerList.deviceList.isNotEmpty()) {
                            _wifiDirectStatus.value = "${peerList.deviceList.size} Wi-Fi Direct peer(s)"
                        }
                    }
                }
            }
        }
    }

    private fun stopWifiDirectReceiver() {
        if (p2pReceiverRegistered) {
            runCatching { context.unregisterReceiver(p2pReceiver) }
            p2pReceiverRegistered = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothDiscovery() {
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btMgr?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _bluetoothStatus.value = "Bluetooth is off"
            return
        }
        if (!btReceiverRegistered) {
            val filter = IntentFilter(BluetoothDevice.ACTION_FOUND)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    context.registerReceiver(btReceiver, filter)
                }
                btReceiverRegistered = true
            }
        }
        runCatching {
            adapter.startDiscovery()
            _bluetoothStatus.value = "Scanning Bluetooth…"
        }.onFailure {
            _bluetoothStatus.value = "Bluetooth permission required"
        }
    }

    @SuppressLint("MissingPermission")
    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == BluetoothDevice.ACTION_FOUND) {
                val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                device ?: return
                val name = runCatching { device.name }.getOrNull().orEmpty()
                if (name.isBlank()) return
                upsertPeer(
                    DiscoveredPeer(
                        id = "bt_${device.address}",
                        name = name,
                        transport = ConnectionTransport.BLUETOOTH,
                        bluetoothAddress = device.address,
                        signalHint = 0.55f
                    )
                )
            }
        }
    }

    private fun stopBluetoothReceiver() {
        if (btReceiverRegistered) {
            runCatching { context.unregisterReceiver(btReceiver) }
            btReceiverRegistered = false
        }
    }

    private val nearbyEndpointCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            upsertPeer(
                DiscoveredPeer(
                    id = "nearby_$endpointId",
                    name = info.endpointName.ifBlank { "Nearby Phone" },
                    transport = ConnectionTransport.NEARBY,
                    endpointId = endpointId,
                    signalHint = 0.9f
                )
            )
        }

        override fun onEndpointLost(endpointId: String) {
            _peers.update { list -> list.filterNot { it.endpointId == endpointId } }
        }
    }

    private val nearbyLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            // Require explicit user confirmation via radar UI before accepting Nearby connections
            upsertPeer(
                DiscoveredPeer(
                    id = "nearby_$endpointId",
                    name = info.endpointName,
                    transport = ConnectionTransport.NEARBY,
                    endpointId = endpointId,
                    verificationCode = info.authenticationDigits,
                    isConnected = false
                )
            )
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                _peers.update { list ->
                    list.map { if (it.endpointId == endpointId) it.copy(isConnected = true) else it }
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            _peers.update { list ->
                list.map { if (it.endpointId == endpointId) it.copy(isConnected = false) else it }
            }
        }
    }

    private val nearbyPayloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {}
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    fun upsertPeer(peer: DiscoveredPeer) {
        _peers.update { list ->
            val idx = list.indexOfFirst { it.id == peer.id || (peer.host != null && it.host == peer.host) }
            if (idx >= 0) {
                list.toMutableList().also { it[idx] = peer }
            } else {
                list + peer
            }
        }
    }

    fun clearPeers() {
        _peers.value = emptyList()
    }

    fun setShakeEnabled(enabled: Boolean) {
        if (enabled && !shakeRegistered) {
            val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            sensorManager.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
            shakeRegistered = true
        } else if (!enabled && shakeRegistered) {
            sensorManager?.unregisterListener(shakeListener)
            shakeRegistered = false
        }
    }

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            event ?: return
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val gForce = sqrt((x * x + y * y + z * z).toDouble()) / SensorManager.GRAVITY_EARTH
            val now = System.currentTimeMillis()
            if (gForce > 2.4 && now - lastShakeTimeMs > 2500L) {
                lastShakeTimeMs = now
                onShakeDetected?.invoke()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun release() {
        stopAdvertising()
        stopDiscovery()
        setShakeEnabled(false)
    }

    companion object {
        const val NSD_SERVICE_TYPE = "_waqasshare._tcp."
        const val NEARBY_SERVICE_ID = "com.aistudio.waqasplayer.share"
    }
}
