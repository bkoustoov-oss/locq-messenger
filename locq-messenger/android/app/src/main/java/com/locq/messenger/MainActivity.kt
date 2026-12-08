package com.locq.messenger

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var bt: LocQBluetooth
    private lateinit var voice: LocQVoice
    private var activePeerAddr: String? = null
    private var dmcActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val statusText = findViewById<TextView>(R.id.statusText)
        val peersContainer = findViewById<LinearLayout>(R.id.peersContainer)
        val inboxText = findViewById<TextView>(R.id.inboxText)
        val boostCheck = findViewById<CheckBox>(R.id.boostCheck)
        val dmcBtn = findViewById<Button>(R.id.dmcBtn)
        val muteBtn = findViewById<Button>(R.id.muteBtn)
        val msgInput = findViewById<EditText>(R.id.msgInput)

        voice = LocQVoice { chan, audio ->
            bt.broadcastFrame(LocQWire.encodeVoice(chan, audio))
        }

        bt = LocQBluetooth(
            context = this,
            onPeersUpdated = { peers ->
                runOnUiThread {
                    peersContainer.removeAllViews()
                    peers.forEach { p ->
                        val btn = Button(this).apply {
                            text = "${p.name} (${p.address}) RSSI:${p.rssi}" + if (p.connected) " [CONNECTED]" else ""
                            setOnClickListener {
                                activePeerAddr = p.address
                                bt.connect(p.address)
                            }
                        }
                        peersContainer.addView(btn)
                    }
                }
            },
            onFrameReceived = { addr, frame ->
                when (val decoded = LocQWire.decode(frame)) {
                    is LocQWire.VoiceFrame -> voice.playIncoming(decoded.channel, decoded.audio)
                    is LocQWire.TextFrame -> {
                        bt.sendFrame(addr, LocQWire.encodeAck(decoded.id))
                        NotificationHelper.show(
                            this,
                            "LocQ Message from ${decoded.from}",
                            decoded.text
                        )
                        runOnUiThread {
                            inboxText.text = "From ${decoded.from}: ${decoded.text} (ACK sent)"
                        }
                    }
                }
            },
            onStatus = { msg ->
                if (msg.startsWith("Connected to ") || msg.startsWith("RFCOMM connected to ")) {
                    NotificationHelper.show(this, "LocQ Peer Connected", msg)
                }
                runOnUiThread { statusText.text = msg }
            }
        )

        findViewById<Button>(R.id.scanBtn).setOnClickListener {
            bt.scan(boostCheck.isChecked)
        }

        findViewById<Button>(R.id.otaBtn).setOnClickListener {
            OtaUpdater.checkAndInstall(this) { msg -> runOnUiThread { statusText.text = msg } }
        }

        dmcBtn.setOnClickListener {
            dmcActive = !dmcActive
            if (dmcActive) {
                voice.startDmc(1)
                dmcBtn.text = "Leave DMC Ch 1"
            } else {
                voice.stop()
                dmcBtn.text = "Join DMC Ch 1"
            }
        }

        muteBtn.setOnClickListener {
            voice.muted = !voice.muted
            muteBtn.text = if (voice.muted) "Unmute" else "Mute"
        }

        findViewById<Button>(R.id.sendBtn).setOnClickListener {
            val peer = activePeerAddr
            val text = msgInput.text.toString()
            if (peer != null && text.isNotEmpty()) {
                val id = UUID.randomUUID().toString().take(8)
                val ok = bt.sendFrame(peer, LocQWire.encodeSimpleText(id, "Android-Node", text))
                statusText.text = if (ok) "Sent $id to $peer" else "Not connected to $peer"
                msgInput.setText("")
            }
        }

        NotificationHelper.ensureChannel(this)
        requestAllPermissions()
        bt.startServer()
        OtaUpdater.checkAndInstall(this, notifyOnlyIfAvailable = true) { msg ->
            runOnUiThread { statusText.text = msg }
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
        }
    }

    override fun onDestroy() {
        voice.stop()
        bt.stop()
        super.onDestroy()
    }
}
