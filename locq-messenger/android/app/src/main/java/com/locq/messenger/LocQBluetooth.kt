package com.locq.messenger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.io.DataInputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

data class BtPeer(
    val address: String,
    val name: String,
    val rssi: Int,
    val connected: Boolean = false,
    val kind: String = "audio_headset"
)

@SuppressLint("MissingPermission")
class LocQBluetooth(
    private val context: Context,
    private val onPeersUpdated: (List<BtPeer>) -> Unit,
    private val onFrameReceived: (String, ByteArray) -> Unit,
    private val onStatus: (String) -> Unit
) {
    companion object {
        val LOCQ_UUID: UUID = UUID.fromString("e2e010c9-0001-4000-8000-00805f9b34fb")
        val LOCQ_PARCEL_UUID = ParcelUuid(LOCQ_UUID)

        fun classifyDevice(dev: BluetoothDevice, overrideName: String?, hasLocqUuid: Boolean): String? {
            val name = (overrideName ?: dev.name ?: "").trim()
            if (name.isEmpty() && !hasLocqUuid) return null
            val l = name.lowercase()

            if (listOf("cardo", "packtalk", "freecom", "spirit", "sena", "20s", "30k", "50s", "50r", "spider", "interphone", "lexin", "freedconn", "n-com").any { l.contains(it) }) {
                return "intercom_dmc"
            }
            if (hasLocqUuid || l.contains("locq")) {
                return "locq_mesh"
            }
            val major = dev.bluetoothClass?.majorDeviceClass ?: 0
            if (major == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                listOf("srs-", "mdr-", "wh-", "wf-", "sony", "buds", "airpods", "jabra", "headset", "ear", "bose", "jbl").any { l.contains(it) }
            ) {
                return "audio_headset"
            }
            // Bonded phones/PCs can act as LocQ Mesh relays
            if (dev.bondState == BluetoothDevice.BOND_BONDED &&
                (major == BluetoothClass.Device.Major.COMPUTER || major == BluetoothClass.Device.Major.PHONE)
            ) {
                return "locq_mesh"
            }
            return null
        }

        private fun categoryRank(kind: String): Int = when (kind) {
            "intercom_dmc" -> 0
            "locq_mesh" -> 1
            else -> 2
        }
    }

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = btManager.adapter
    private val peers = ConcurrentHashMap<String, BtPeer>()
    private val sockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val gatts = ConcurrentHashMap<String, BluetoothGatt>()
    private var serverSocket: BluetoothServerSocket? = null
    private var headsetProxy: BluetoothHeadset? = null
    private var a2dpProxy: BluetoothA2dp? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var leScanning = false
    @Volatile private var lastEmitMs = 0L
    @Volatile var earpieceAddress: String? = null
    @Volatile var intercomAddress: String? = null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HEADSET) headsetProxy = proxy as? BluetoothHeadset
            if (profile == BluetoothProfile.A2DP) a2dpProxy = proxy as? BluetoothA2dp
            (proxy?.connectedDevices ?: emptyList()).forEach { dev ->
                val kind = classifyDevice(dev, dev.name, false) ?: return@forEach
                val name = dev.name ?: dev.address
                peers[dev.address] = BtPeer(dev.address, name, -50, true, kind)
                if (kind == "audio_headset") earpieceAddress = dev.address
                else if (kind == "intercom_dmc") intercomAddress = dev.address
                LocQVault.saveDevice(context, TrustedDevice(dev.address, name, kind, true))
            }
            emitStablePeers(force = true)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HEADSET) headsetProxy = null
            if (profile == BluetoothProfile.A2DP) a2dpProxy = null
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val dev: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (-75).toShort()).toInt()
                    dev?.let { handleDiscoveredDevice(it, rssi, null, false) }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val dev: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    if (dev != null && state == BluetoothDevice.BOND_BONDED) {
                        val kind = classifyDevice(dev, dev.name, false) ?: "audio_headset"
                        LocQVault.saveDevice(context, TrustedDevice(dev.address, dev.name ?: dev.address, kind, true))
                        onStatus("Paired & signed ${dev.name ?: dev.address}")
                        connect(dev.address)
                    }
                }
            }
        }
    }

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val dev = result?.device ?: return
            val advName = result.scanRecord?.deviceName ?: dev.name
            val hasLocq = result.scanRecord?.serviceUuids?.contains(LOCQ_PARCEL_UUID) == true
            handleDiscoveredDevice(dev, result.rssi, advName, hasLocq)
        }
    }

    private fun handleDiscoveredDevice(dev: BluetoothDevice, rssi: Int, advName: String?, hasLocq: Boolean) {
        val kind = classifyDevice(dev, advName, hasLocq) ?: return
        val addr = dev.address
        val name = (advName ?: dev.name ?: addr).trim()
        val isConn = sockets.containsKey(addr) || gatts.containsKey(addr) ||
            (headsetProxy?.connectedDevices?.any { it.address == addr } == true) ||
            (a2dpProxy?.connectedDevices?.any { it.address == addr } == true)

        val prev = peers[addr]
        val stableRssi = if (prev != null && kotlin.math.abs(prev.rssi - rssi) < 4) prev.rssi else rssi
        peers[addr] = BtPeer(addr, name, stableRssi, isConn, kind)
        emitStablePeers(force = prev == null || prev.connected != isConn)

        // Auto-connect previously signed/paired devices & Cardo/Sena DMC
        val trusted = LocQVault.loadDevices(context).any { it.address == addr && it.autoConnect }
        if ((kind == "intercom_dmc" || trusted) && !isConn) {
            if (dev.bondState != BluetoothDevice.BOND_BONDED) {
                onStatus("Auto-pairing $name...")
                dev.createBond()
            } else {
                LocQVault.saveDevice(context, TrustedDevice(addr, name, kind, true))
                connect(addr)
            }
        }
    }

    private fun emitStablePeers(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastEmitMs < 800L) return
        lastEmitMs = now
        val sorted = peers.values.sortedWith(
            compareByDescending<BtPeer> { it.connected }
                .thenBy { categoryRank(it.kind) }
                .thenBy { it.name.lowercase() }
                .thenBy { it.address }
        )
        onPeersUpdated(sorted)
    }

    fun startServer() {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Bluetooth disabled — enable BT to scan RX/TX devices")
            return
        }
        running = true
        adapter.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)
        adapter.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        context.registerReceiver(receiver, filter)
        autoConnectTrusted()

        thread(isDaemon = true) {
            try {
                serverSocket = adapter.listenUsingInsecureRfcommWithServiceRecord("LocQMesh", LOCQ_UUID)
                onStatus("Ready • Categorized RX/TX scanner & Signed Vault active")
                while (running) {
                    val sock = serverSocket?.accept() ?: break
                    val addr = sock.remoteDevice.address
                    val name = sock.remoteDevice.name ?: addr
                    val kind = "locq_mesh"
                    sockets[addr] = sock
                    peers[addr] = BtPeer(addr, name, -50, true, kind)
                    LocQVault.saveDevice(context, TrustedDevice(addr, name, kind, true))
                    emitStablePeers(force = true)
                    onStatus("LocQ peer connected: $name")
                    readLoop(addr, sock)
                }
            } catch (e: Exception) {
                if (running) onStatus("Server notice: ${e.message}")
            }
        }
    }

    fun autoConnectTrusted() {
        val trusted = LocQVault.loadDevices(context).filter { it.autoConnect }
        trusted.forEach { td ->
            peers[td.address] = BtPeer(td.address, td.name, -60, false, td.kind)
            if (td.kind == "audio_headset") earpieceAddress = td.address
            else if (td.kind == "intercom_dmc") intercomAddress = td.address
        }
        if (trusted.isNotEmpty()) emitStablePeers(force = true)
    }

    fun scan(longRangeDmc: Boolean) {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Enable Bluetooth first")
            return
        }
        // Refresh bonded RX/TX devices cleanly
        adapter.bondedDevices?.forEach { d ->
            val kind = classifyDevice(d, d.name, false) ?: return@forEach
            val isConn = sockets.containsKey(d.address) ||
                (headsetProxy?.connectedDevices?.any { it.address == d.address } == true) ||
                (a2dpProxy?.connectedDevices?.any { it.address == d.address } == true)
            peers[d.address] = BtPeer(d.address, d.name ?: d.address, if (isConn) -50 else -62, isConn, kind)
        }
        emitStablePeers(force = true)

        if (adapter.isDiscovering) adapter.cancelDiscovery()
        adapter.startDiscovery()

        if (!leScanning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                if (longRangeDmc) {
                    builder.setLegacy(false)
                    builder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                }
                leScanning = true
                adapter.bluetoothLeScanner?.startScan(null, builder.build(), leCallback)
                mainHandler.postDelayed({ stopLeScan() }, 8000L)
            } catch (_: Exception) { leScanning = false }
        }
        onStatus(if (longRangeDmc) "Scanning RX/TX Intercoms & LocQ nodes (8s)..." else "Scanning RX/TX devices...")
    }

    private fun stopLeScan() {
        if (!leScanning) return
        leScanning = false
        try { adapter?.bluetoothLeScanner?.stopScan(leCallback) } catch (_: Exception) {}
        onStatus("Scan complete • ${peers.size} RX/TX devices")
    }

    fun connect(address: String) {
        val dev = adapter?.getRemoteDevice(address) ?: return
        val name = dev.name ?: peers[address]?.name ?: address
        val kind = peers[address]?.kind ?: classifyDevice(dev, name, false) ?: "audio_headset"
        if (kind == "audio_headset") earpieceAddress = address else intercomAddress = address

        thread(isDaemon = true) {
            try {
                if (adapter.isDiscovering) adapter.cancelDiscovery()
                if (dev.bondState != BluetoothDevice.BOND_BONDED) {
                    onStatus("Pairing with $name...")
                    dev.createBond()
                    return@thread
                }

                if (kind == "intercom_dmc" || kind == "audio_headset") {
                    val linked = connectAudioProfiles(dev)
                    if (kind == "intercom_dmc") connectGatt(dev, name, kind)
                    if (linked) {
                        peers[address] = BtPeer(address, name, -50, true, kind)
                        LocQVault.saveDevice(context, TrustedDevice(address, name, kind, true))
                        emitStablePeers(force = true)
                        onStatus("Audio HFP/A2DP active: $name")
                    } else {
                        onStatus("Bonded $name — tap 'Open Cardo/Sena App' or BT Settings if idle")
                    }
                    return@thread
                }

                // LocQ <-> LocQ mesh peer over RFCOMM
                val sock = openLocqRfcomm(dev)
                sockets[address] = sock
                peers[address] = BtPeer(address, name, -52, true, kind)
                LocQVault.saveDevice(context, TrustedDevice(address, name, kind, true))
                emitStablePeers(force = true)
                onStatus("LocQ Mesh connected: $name")
                readLoop(address, sock)
            } catch (e: Exception) {
                onStatus("Connect notice ($name): ${e.message}")
            }
        }
    }

    private fun connectAudioProfiles(dev: BluetoothDevice): Boolean {
        var ok = false
        try {
            headsetProxy?.let { proxy ->
                if (proxy.connectedDevices.any { it.address == dev.address }) ok = true
                else {
                    val m = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                    if (m.invoke(proxy, dev) == true) ok = true
                }
            }
        } catch (_: Exception) {}
        try {
            a2dpProxy?.let { proxy ->
                if (proxy.connectedDevices.any { it.address == dev.address }) ok = true
                else {
                    val m = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                    if (m.invoke(proxy, dev) == true) ok = true
                }
            }
        } catch (_: Exception) {}
        routeAudioToBt()
        return ok
    }

    private fun connectGatt(dev: BluetoothDevice, name: String, kind: String) {
        if (gatts.containsKey(dev.address)) return
        dev.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatts[dev.address] = gatt
                    gatt.discoverServices()
                    peers[dev.address] = BtPeer(dev.address, name, -50, true, kind)
                    LocQVault.saveDevice(context, TrustedDevice(dev.address, name, kind, true))
                    emitStablePeers(force = true)
                    onStatus("DMC GATT link active: $name")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    gatts.remove(dev.address)
                    gatt.close()
                    peers[dev.address]?.let { peers[dev.address] = it.copy(connected = false) }
                    emitStablePeers(force = true)
                }
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    @Suppress("DEPRECATION")
    private fun routeAudioToBt() {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val btDev = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btDev != null) am.setCommunicationDevice(btDev)
            } else {
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }
        } catch (_: Exception) {}
    }

    private fun openLocqRfcomm(dev: BluetoothDevice): BluetoothSocket {
        try {
            val s = dev.createRfcommSocketToServiceRecord(LOCQ_UUID)
            s.connect()
            return s
        } catch (_: Exception) {}
        try {
            val s = dev.createInsecureRfcommSocketToServiceRecord(LOCQ_UUID)
            s.connect()
            return s
        } catch (_: Exception) {}
        val m = dev.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
        val s = m.invoke(dev, 1) as BluetoothSocket
        s.connect()
        return s
    }

    fun sendFrame(address: String, payload: ByteArray): Boolean {
        val sock = sockets[address] ?: return false
        return try {
            val out: OutputStream = sock.outputStream
            synchronized(out) {
                out.write(LocQWire.frameWithLength(payload))
                out.flush()
            }
            true
        } catch (_: Exception) {
            sockets.remove(address)
            false
        }
    }

    fun broadcastFrame(payload: ByteArray) {
        for (addr in sockets.keys) sendFrame(addr, payload)
    }

    private fun readLoop(addr: String, sock: BluetoothSocket) {
        thread(isDaemon = true) {
            try {
                val dis = DataInputStream(sock.inputStream)
                while (running && sock.isConnected) {
                    val len = dis.readInt()
                    if (len <= 0 || len > 1048576) break
                    val buf = ByteArray(len)
                    dis.readFully(buf)
                    onFrameReceived(addr, buf)
                }
            } catch (_: Exception) {
            } finally {
                sockets.remove(addr)
                peers[addr]?.let { peers[addr] = it.copy(connected = false) }
                emitStablePeers(force = true)
                onStatus("Disconnected: $addr")
            }
        }
    }

    fun stop() {
        running = false
        stopLeScan()
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        gatts.values.forEach { try { it.close() } catch (_: Exception) {} }
        gatts.clear()
        sockets.values.forEach { try { it.close() } catch (_: Exception) {} }
        sockets.clear()
        headsetProxy?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        a2dpProxy?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
    }
}
