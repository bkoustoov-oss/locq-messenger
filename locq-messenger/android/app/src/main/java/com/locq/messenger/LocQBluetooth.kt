package com.locq.messenger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import java.io.DataInputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

data class BtPeer(
    val address: String,
    val name: String,
    val rssi: Int,
    val connected: Boolean = false
)

@SuppressLint("MissingPermission")
class LocQBluetooth(
    private val context: Context,
    private val onPeersUpdated: (List<BtPeer>) -> Unit,
    private val onFrameReceived: (String, ByteArray) -> Unit,
    private val onStatus: (String) -> Unit
) {
    companion object {
        // Matches native/locq_bt_win.cs LOCQ_UUID
        val LOCQ_UUID: UUID = UUID.fromString("e2e010c9-0001-4000-8000-00805f9b34fb")
    }

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = btManager.adapter
    private val peers = ConcurrentHashMap<String, BtPeer>()
    private val sockets = ConcurrentHashMap<String, BluetoothSocket>()
    private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var running = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (BluetoothDevice.ACTION_FOUND == intent?.action) {
                val device: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (-75).toShort()).toInt()
                if (device != null) {
                    val addr = device.address
                    val name = device.name ?: "BT-$addr"
                    peers[addr] = BtPeer(addr, name, rssi, sockets.containsKey(addr))
                    onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                }
            }
        }
    }

    fun startServer() {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Bluetooth is disabled")
            return
        }
        running = true
        context.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
        thread(isDaemon = true) {
            try {
                serverSocket = adapter.listenUsingInsecureRfcommWithServiceRecord("LocQMesh", LOCQ_UUID)
                onStatus("RFCOMM server listening for LocQ peers")
                while (running) {
                    val sock = serverSocket?.accept() ?: break
                    val addr = sock.remoteDevice.address
                    sockets[addr] = sock
                    peers[addr] = BtPeer(addr, sock.remoteDevice.name ?: addr, -50, true)
                    onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                    onStatus("Connected to $addr")
                    readLoop(addr, sock)
                }
            } catch (e: Exception) {
                if (running) onStatus("Server error: ${e.message}")
            }
        }
    }

    fun scan(increasedField: Boolean) {
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Enable Bluetooth first")
            return
        }
        // Seed bonded/paired devices immediately
        adapter.bondedDevices?.forEach { d ->
            peers[d.address] = BtPeer(d.address, d.name ?: d.address, if (increasedField) -58 else -64, sockets.containsKey(d.address))
        }
        onPeersUpdated(peers.values.sortedByDescending { it.rssi })

        if (adapter.isDiscovering) adapter.cancelDiscovery()
        adapter.startDiscovery()
        onStatus(if (increasedField) "Scanning (Increased Field active inquiry)..." else "Scanning nearby Bluetooth...")
    }

    fun connect(address: String) {
        val dev = adapter?.getRemoteDevice(address) ?: return
        thread(isDaemon = true) {
            try {
                if (adapter.isDiscovering) adapter.cancelDiscovery()
                val sock = openClientSocket(dev)
                sockets[address] = sock
                peers[address] = BtPeer(address, dev.name ?: address, -52, true)
                onPeersUpdated(peers.values.sortedByDescending { it.rssi })
                onStatus("RFCOMM connected to $address")
                readLoop(address, sock)
            } catch (e: Exception) {
                onStatus("Connect failed ($address): ${e.message}")
            }
        }
    }

    private fun openClientSocket(dev: BluetoothDevice): BluetoothSocket {
        // 1. Standard secure SDP RFCOMM
        try {
            val s = dev.createRfcommSocketToServiceRecord(LOCQ_UUID)
            s.connect()
            return s
        } catch (_: Exception) { }

        // 2. Insecure SDP RFCOMM (avoids SSP/PIN timeout with Windows)
        try {
            val s = dev.createInsecureRfcommSocketToServiceRecord(LOCQ_UUID)
            s.connect()
            return s
        } catch (_: Exception) { }

        // 3. Channel 1 RFCOMM fallback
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
        for (addr in sockets.keys) {
            sendFrame(addr, payload)
        }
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
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        sockets.values.forEach { try { it.close() } catch (_: Exception) {} }
        sockets.clear()
    }
}
