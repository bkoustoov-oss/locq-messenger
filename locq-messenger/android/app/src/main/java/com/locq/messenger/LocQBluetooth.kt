package com.locq.messenger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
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
    val kind: String = "bt_peer"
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

        fun identifyKind(name: String, addr: String): String {
            val l = "$name $addr".lowercase()
            return when {
                listOf("cardo", "packtalk", "freecom", "spirit").any { l.contains(it) } -> "cardo_dmc"
                listOf("sena", "20s", "50s", "50r", "spider").any { l.contains(it) } -> "sena_mesh"
                listOf("buds", "airpods", "mdr", "wh-", "wf-", "ear", "headset", "jabra", "sony").any { l.contains(it) } -> "earpiece"
                else -> "bt_peer"
            }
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
    @Volatile private var running = false
    @Volatile var earpieceAddress: String? = null
    @Volatile var intercomAddress: String? = null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HEADSET) headsetProxy = proxy as? BluetoothHeadset
            if (profile == BluetoothProfile.A2DP) a2dpProxy = proxy as? BluetoothA2dp
            (proxy?.connectedDevices ?: emptyList()).forEach { dev ->
                val name = dev.name ?: dev.address
                val kind = identifyKind(name, dev.address)
                peers[dev.address] = BtPeer(dev.address, name, -50, true, kind)
                if (kind == "earpiece") earpieceAddress = dev.address
                else if (kind == "cardo_dmc" || kind == "sena_mesh") intercomAddress = dev.address
                LocQVault.saveDevice(context, TrustedDevice(dev.address, name, kind, true))
            }
            if (peers.isNotEmpty()) onPeersUpdated(peers.values.sortedByDescending { it.rssi })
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
                    dev?.let { handleDiscoveredDevice(it, rssi) }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val dev: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    if (dev != null && state == BluetoothDevice.BOND_BONDED) {
                        val kind = identifyKind(dev.name ?: "", dev.address)
                        LocQVault.saveDevice(context, TrustedDevice(dev.address, dev.name ?: dev.address, kind, true))
                        onStatus("Auto-paired & signed ${dev.name ?: dev.address}")
                        connect(dev.address)
                    }
                }
            }
        }
    }

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val dev = result?.device ?: return
            val advName = result.scanRecord?.deviceName ?: dev.name ?: "BLE-${dev.address}"
            handleDiscoveredDevice(dev, result.rssi, advName)
        }
    }

    private fun handleDiscoveredDevice(dev: BluetoothDevice, rssi: Int, overrideName: String? = null) {
        val addr = dev.address
        val name = overrideName ?: dev.name ?: "BT-$addr"
        val kind = identifyKind(name, addr)
        val isConn = sockets.containsKey(addr) || gatts.containsKey(addr) ||
            (headsetProxy?.connectedDevices?.any { it.address == addr } == true)
        peers[addr] = BtPeer(addr, name, rssi, isConn, kind)
        onPeersUpdated(peers.values.sortedByDescending { it.rssi })

        val trusted = LocQVault.loadDevices(context).any { it.address == addr && it.autoConnect }
        if (kind == "cardo_dmc" || kind == "sena_mesh" || trusted) {
            if (dev.bondState != BluetoothDevice.BOND_BONDED) {
                onStatus("Auto-pairing $name...")
                dev.createBond()
            } else if (!isConn) {
                LocQVault.saveDevice(context, TrustedDevice(addr, name, kind, true))
                connect(addr)
            }
        }
    }

    fun startServer() {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Bluetooth disabled — enable BT to scan & auto-sync")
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
                onStatus("RFCOMM + HFP/A2DP ready • Signed Vault active")
                while (running) {
                    val sock = serverSocket?.accept() ?: break
                    val addr = sock.remoteDevice.address
                    val name = sock.remoteDevice.name ?: addr
                    val kind = identifyKind(name, addr)
                    sockets[addr] = sock
                    peers[addr] = BtPeer(addr, name, -50, true, kind)
                    LocQVault.saveDevice(context, TrustedDevice(addr, name, kind, true))
                    onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                    onStatus("Connected to $name ($addr)")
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
            if (td.kind == "earpiece") earpieceAddress = td.address
            else if (td.kind == "cardo_dmc" || td.kind == "sena_mesh") intercomAddress = td.address
            connect(td.address)
        }
        if (trusted.isNotEmpty()) onPeersUpdated(peers.values.sortedByDescending { it.rssi })
    }

    fun scan(longRangeDmc: Boolean) {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Enable Bluetooth first")
            return
        }
        adapter.bondedDevices?.forEach { d ->
            val kind = identifyKind(d.name ?: "", d.address)
            val isConn = sockets.containsKey(d.address) ||
                (headsetProxy?.connectedDevices?.any { it.address == d.address } == true)
            peers[d.address] = BtPeer(d.address, d.name ?: d.address, if (longRangeDmc) -56 else -64, isConn, kind)
        }
        onPeersUpdated(peers.values.sortedByDescending { it.rssi })

        if (adapter.isDiscovering) adapter.cancelDiscovery()
        adapter.startDiscovery()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val builder = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                if (longRangeDmc) {
                    builder.setLegacy(false)
                    builder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                }
                adapter.bluetoothLeScanner?.startScan(null, builder.build(), leCallback)
            } catch (_: Exception) {}
        }
        onStatus(if (longRangeDmc) "Scanning Classic + BLE Long-Range (DMC Auto-Pair)..." else "Scanning Classic + BLE nearby...")
    }

    fun connect(address: String) {
        val dev = adapter?.getRemoteDevice(address) ?: return
        val name = dev.name ?: peers[address]?.name ?: address
        val kind = identifyKind(name, address)
        if (kind == "earpiece") earpieceAddress = address else intercomAddress = address

        thread(isDaemon = true) {
            try {
                if (adapter.isDiscovering) adapter.cancelDiscovery()
                if (dev.bondState != BluetoothDevice.BOND_BONDED &&
                    (kind == "cardo_dmc" || kind == "sena_mesh" || kind == "earpiece")
                ) {
                    dev.createBond()
                }

                // For Cardo / Sena / Earpiece headsets: connect system HFP + A2DP + BLE GATT!
                if (kind == "cardo_dmc" || kind == "sena_mesh" || kind == "earpiece") {
                    connectAudioProfiles(dev)
                    connectGatt(dev, name, kind)
                    return@thread
                }

                // For LocQ <-> LocQ mesh peers (Windows/Ubuntu/Android): use LOCQ_UUID RFCOMM
                val sock = openLocqRfcomm(dev)
                sockets[address] = sock
                peers[address] = BtPeer(address, name, -52, true, kind)
                LocQVault.saveDevice(context, TrustedDevice(address, name, kind, true))
                onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                onStatus("RFCOMM connected to $name ($kind)")
                readLoop(address, sock)
            } catch (e: Exception) {
                onStatus("Connect notice ($name): ${e.message}")
            }
        }
    }

    private fun connectAudioProfiles(dev: BluetoothDevice) {
        try {
            headsetProxy?.let { proxy ->
                val m = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                m.invoke(proxy, dev)
            }
        } catch (_: Exception) {}
        try {
            a2dpProxy?.let { proxy ->
                val m = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                m.invoke(proxy, dev)
            }
        } catch (_: Exception) {}
        routeAudioToBt()
    }

    private fun connectGatt(dev: BluetoothDevice, name: String, kind: String) {
        dev.connectGatt(context, true, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatts[dev.address] = gatt
                    gatt.discoverServices()
                    peers[dev.address] = BtPeer(dev.address, name, -50, true, kind)
                    LocQVault.saveDevice(context, TrustedDevice(dev.address, name, kind, true))
                    onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                    onStatus("Connected ($kind): $name")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    gatts.remove(dev.address)
                    peers[dev.address]?.let { peers[dev.address] = it.copy(connected = false) }
                    onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                }
            }
        }, BluetoothDevice.TRANSPORT_AUTO)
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
                onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                onStatus("Disconnected: $addr")
            }
        }
    }

    fun stop() {
        running = false
        try { adapter?.bluetoothLeScanner?.stopScan(leCallback) } catch (_: Exception) {}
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
