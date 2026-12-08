package com.locq.messenger

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var bt: LocQBluetooth
    private lateinit var voice: LocQVoice
    private lateinit var radarView: MeshRadarView
    private lateinit var audioMeter: AudioMeterView

    private var activePeerAddr: String? = null
    private var dmcChannel = 1
    private var dmcActive = false
    private var isScanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val versionBadge = findViewById<TextView>(R.id.versionBadge)
        versionBadge.text = "v${BuildConfig.VERSION_NAME} • AGPL-2.0 • Zero-SIM BT"

        val statusText = findViewById<TextView>(R.id.statusText)
        val otaProgress = findViewById<ProgressBar>(R.id.otaProgress)
        val peersHeader = findViewById<TextView>(R.id.peersHeader)
        val peersContainer = findViewById<LinearLayout>(R.id.peersContainer)
        val inboxContainer = findViewById<LinearLayout>(R.id.inboxContainer)
        val activePeerLabel = findViewById<TextView>(R.id.activePeerLabel)
        val boostCheck = findViewById<SwitchMaterial>(R.id.boostCheck)
        val chDisplay = findViewById<TextView>(R.id.chDisplay)
        val dmcBadge = findViewById<TextView>(R.id.dmcStateBadge)
        val dmcBtn = findViewById<MaterialButton>(R.id.dmcBtn)
        val muteBtn = findViewById<MaterialButton>(R.id.muteBtn)
        val pttModeBtn = findViewById<MaterialButton>(R.id.pttModeBtn)
        val pttHoldBtn = findViewById<MaterialButton>(R.id.pttHoldBtn)
        val msgInput = findViewById<EditText>(R.id.msgInput)

        radarView = findViewById(R.id.radarView)
        audioMeter = findViewById(R.id.audioMeter)

        voice = LocQVoice(
            sendVoiceFrame = { chan, audio ->
                bt.broadcastFrame(LocQWire.encodeVoice(chan, audio))
            },
            onAudioLevel = { rms ->
                audioMeter.setAudioLevel(rms, dmcActive && !voice.muted)
            }
        )

        bt = LocQBluetooth(
            context = this,
            onPeersUpdated = { peers ->
                runOnUiThread {
                    radarView.update(peers, isScanning, boostCheck.isChecked)
                    peersHeader.text = "Discovered Devices (${peers.size})"
                    peersContainer.removeAllViews()
                    peers.forEach { p ->
                        peersContainer.addView(buildPeerCard(p, activePeerLabel))
                    }
                }
            },
            onFrameReceived = { addr, frame ->
                when (val decoded = LocQWire.decode(frame)) {
                    is LocQWire.VoiceFrame -> voice.playIncoming(decoded.channel, decoded.audio)
                    is LocQWire.TextFrame -> {
                        bt.sendFrame(addr, LocQWire.encodeAck(decoded.id))
                        NotificationHelper.show(this, "LocQ Message from ${decoded.from}", decoded.text)
                        runOnUiThread {
                            inboxContainer.addView(buildInboxCard(decoded.from, decoded.text, inboxContainer), 0)
                        }
                    }
                }
            },
            onStatus = { msg ->
                if (msg.startsWith("Connected to ") || msg.startsWith("RFCOMM connected to ")) {
                    NotificationHelper.show(this, "LocQ Peer Connected", msg)
                    isScanning = false
                }
                runOnUiThread { statusText.text = msg }
            }
        )

        findViewById<MaterialButton>(R.id.scanBtn).setOnClickListener {
            isScanning = true
            radarView.update(emptyList(), true, boostCheck.isChecked)
            bt.scan(boostCheck.isChecked)
        }

        findViewById<MaterialButton>(R.id.discBtn).setOnClickListener {
            makeDiscoverable()
        }

        findViewById<MaterialButton>(R.id.otaBtn).setOnClickListener {
            otaProgress.visibility = View.VISIBLE
            otaProgress.progress = 0
            OtaUpdater.checkAndInstall(
                context = this,
                notifyOnlyIfAvailable = false,
                onProgress = { pct -> runOnUiThread { otaProgress.progress = pct } },
                onStatus = { msg ->
                    runOnUiThread {
                        statusText.text = msg
                        if (msg.startsWith("Already") || msg.startsWith("OTA error") || msg.startsWith("Enable")) {
                            otaProgress.visibility = View.GONE
                        }
                    }
                }
            )
        }

        findViewById<MaterialButton>(R.id.chDownBtn).setOnClickListener {
            dmcChannel = if (dmcChannel > 1) dmcChannel - 1 else 15
            chDisplay.text = "CH ${dmcChannel.toString().padStart(2, '0')}"
            if (dmcActive) voice.startDmc(dmcChannel)
        }

        findViewById<MaterialButton>(R.id.chUpBtn).setOnClickListener {
            dmcChannel = if (dmcChannel < 15) dmcChannel + 1 else 1
            chDisplay.text = "CH ${dmcChannel.toString().padStart(2, '0')}"
            if (dmcActive) voice.startDmc(dmcChannel)
        }

        dmcBtn.setOnClickListener {
            dmcActive = !dmcActive
            if (dmcActive) {
                voice.startDmc(dmcChannel)
                dmcBtn.text = "Leave DMC"
                dmcBadge.text = "DMC CH $dmcChannel"
                dmcBadge.setTextColor(Color.parseColor("#10B981"))
            } else {
                voice.stop()
                dmcBtn.text = "Join DMC"
                dmcBadge.text = "IDLE"
                dmcBadge.setTextColor(Color.parseColor("#94A3B8"))
                audioMeter.setAudioLevel(0f, false)
            }
        }

        muteBtn.setOnClickListener {
            voice.muted = !voice.muted
            muteBtn.text = if (voice.muted) "Mic: MUTED" else "Mic: LIVE"
        }

        pttModeBtn.setOnClickListener {
            voice.pttMode = !voice.pttMode
            pttModeBtn.text = if (voice.pttMode) "Mode: PTT" else "Mode: VOX"
            pttHoldBtn.visibility = if (voice.pttMode) View.VISIBLE else View.GONE
        }

        pttHoldBtn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> voice.pttPressed = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> voice.pttPressed = false
            }
            false
        }

        findViewById<MaterialButton>(R.id.sendBtn).setOnClickListener {
            val peer = activePeerAddr
            val text = msgInput.text.toString()
            if (peer != null && text.isNotEmpty()) {
                val id = UUID.randomUUID().toString().take(8)
                val ok = bt.sendFrame(peer, LocQWire.encodeSimpleText(id, Build.MODEL, text))
                statusText.text = if (ok) "Sent $id to $peer (encrypted)" else "Not connected to $peer"
                msgInput.setText("")
            } else {
                statusText.text = "Connect to a device first, then type a message."
            }
        }

        NotificationHelper.ensureChannel(this)
        requestAllPermissions()
        bt.startServer()
        OtaUpdater.checkAndInstall(this, notifyOnlyIfAvailable = true) { msg ->
            runOnUiThread { statusText.text = msg }
        }
    }

    private fun buildPeerCard(p: BtPeer, activePeerLabel: TextView): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(28, 22, 28, 22)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (p.connected) "#0D241C" else "#0C1320"))
                setStroke(2, Color.parseColor(if (p.connected) "#10B981" else "#1E293B"))
                cornerRadius = 24f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = 14
            layoutParams = lp
        }

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = p.name
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        info.addView(TextView(this).apply {
            val q = if (p.rssi >= -60) "STRONG" else if (p.rssi >= -75) "FAIR" else "WEAK"
            text = "${p.address} • ${p.rssi} dBm ($q)"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
        })

        val btn = MaterialButton(this).apply {
            text = if (p.connected) "Selected" else "Connect"
            textSize = 11f
            cornerRadius = 18
            setBackgroundColor(Color.parseColor(if (p.connected) "#10B981" else "#2563EB"))
            setTextColor(Color.parseColor(if (p.connected) "#042F2E" else "#FFFFFF"))
            setOnClickListener {
                activePeerAddr = p.address
                activePeerLabel.text = "Target: ${p.name} (${p.address})"
                if (!p.connected) bt.connect(p.address)
            }
        }

        card.addView(info)
        card.addView(btn)
        return card
    }

    private fun buildInboxCard(from: String, body: String, container: LinearLayout): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(26, 20, 26, 20)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1A2E"))
                setStroke(2, Color.parseColor("#3B82F6"))
                cornerRadius = 22f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = 12
            layoutParams = lp
        }

        val txt = TextView(this).apply {
            text = "$from: $body"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val burn = MaterialButton(this).apply {
            text = "Burn"
            textSize = 11f
            cornerRadius = 16
            setBackgroundColor(Color.parseColor("#EF4444"))
            setOnClickListener { container.removeView(card) }
        }
        card.addView(txt)
        card.addView(burn)
        return card
    }

    @SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
        }
        startActivity(intent)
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
