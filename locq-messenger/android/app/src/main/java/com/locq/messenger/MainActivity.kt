package com.locq.messenger

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var bt: LocQBluetooth
    private lateinit var voice: LocQVoice
    private lateinit var musicShare: LocQMusicShare
    private lateinit var voiceCmd: LocQVoiceCommand
    private lateinit var radarView: MeshRadarView
    private lateinit var audioMeter: AudioMeterView

    private var activePeerAddr: String? = null
    private var dmcChannel = 1
    private var dmcActive = false
    private var isScanning = false
    private var callMuted = false
    private var callSharing = false
    private var lastPeersDigest = ""

    private val mediaProjLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mgr.getMediaProjection(res.resultCode, res.data!!)
            musicShare.startCapture(proj, "YouTube / Media")
            voiceCmd.speakConfirmation("Music sharing started")
            findViewById<MaterialButton>(R.id.musicShareBtn).text = "Stop Music"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val versionBadge = findViewById<TextView>(R.id.versionBadge)
        versionBadge.text = "v${BuildConfig.VERSION_NAME} • Signed Vault • Cardo/Sena DMC"

        val integrityBadge = findViewById<TextView>(R.id.integrityBadge)
        val integ = IntegrityVerifier.verify(this)
        integrityBadge.text = if (integ.clean) "SIGNED OK (${integ.certShort})" else "TAMPER ALERT!"
        integrityBadge.setTextColor(Color.parseColor(if (integ.clean) "#10B981" else "#EF4444"))

        val statusText = findViewById<TextView>(R.id.statusText)
        val otaProgress = findViewById<ProgressBar>(R.id.otaProgress)
        val peersHeader = findViewById<TextView>(R.id.peersHeader)
        val peersContainer = findViewById<LinearLayout>(R.id.peersContainer)
        val inboxContainer = findViewById<LinearLayout>(R.id.inboxContainer)
        val activePeerLabel = findViewById<TextView>(R.id.activePeerLabel)
        val dualRouteLabel = findViewById<TextView>(R.id.dualRouteLabel)
        val boostCheck = findViewById<SwitchMaterial>(R.id.boostCheck)
        val chDisplay = findViewById<TextView>(R.id.chDisplay)
        val dmcBadge = findViewById<TextView>(R.id.dmcStateBadge)
        val dmcBtn = findViewById<MaterialButton>(R.id.dmcBtn)
        val muteBtn = findViewById<MaterialButton>(R.id.muteBtn)
        val pttModeBtn = findViewById<MaterialButton>(R.id.pttModeBtn)
        val pttHoldBtn = findViewById<MaterialButton>(R.id.pttHoldBtn)
        val musicShareBtn = findViewById<MaterialButton>(R.id.musicShareBtn)
        val voiceCmdBtn = findViewById<MaterialButton>(R.id.voiceCmdBtn)
        val duckSeek = findViewById<SeekBar>(R.id.duckSeek)
        val duckLabel = findViewById<TextView>(R.id.duckLabel)
        val msgInput = findViewById<EditText>(R.id.msgInput)

        radarView = findViewById(R.id.radarView)
        audioMeter = findViewById(R.id.audioMeter)

        voiceCmd = LocQVoiceCommand(this) { phrase ->
            handleVoiceCommand(phrase, statusText, dmcBtn, muteBtn, musicShareBtn)
        }

        musicShare = LocQMusicShare(this) { audio ->
            bt.broadcastFrame(LocQWire.encodeMedia(dmcChannel, audio))
        }

        voice = LocQVoice(
            sendVoiceFrame = { chan, audio ->
                bt.broadcastFrame(LocQWire.encodeVoice(chan, audio))
            },
            onAudioLevel = { rms ->
                audioMeter.setAudioLevel(rms, dmcActive && !voice.muted)
            }
        )

        LocQCallListener.onCallEvent = { src, caller, st ->
            runOnUiThread {
                statusText.text = "$src call $st: $caller"
                if (st == "ringing") {
                    NotificationHelper.show(this, "Incoming $src Call", "$caller — Say 'answer' or 'reject'")
                    voiceCmd.speakConfirmation("Incoming $src call from $caller")
                }
            }
        }

        bt = LocQBluetooth(
            context = this,
            onPeersUpdated = { peers ->
                runOnUiThread {
                    radarView.update(peers, isScanning, boostCheck.isChecked)
                    peersHeader.text = "RX/TX Devices by Category (${peers.size})"
                    val ear = bt.earpieceAddress ?: "None"
                    val inter = bt.intercomAddress ?: "Near-Messaging"
                    dualRouteLabel.text = "Earpiece: $ear • Remote TX/RX: $inter"
                    val digest = peers.joinToString("|") { "${it.address}:${it.connected}:${it.kind}:${it.name}" }
                    if (digest != lastPeersDigest) {
                        lastPeersDigest = digest
                        renderCategorizedPeers(peers, peersContainer, activePeerLabel)
                    }
                }
            },
            onFrameReceived = { addr, frame ->
                when (val decoded = LocQWire.decode(frame)) {
                    is LocQWire.VoiceFrame -> voice.playIncoming(decoded.channel, decoded.audio)
                    is LocQWire.MediaFrame -> voice.playIncoming(decoded.channel, decoded.audio)
                    is LocQWire.CallFrame  -> voice.playIncoming(decoded.channel, decoded.audio)
                    is LocQWire.TextFrame  -> {
                        bt.sendFrame(addr, LocQWire.encodeAck(decoded.id))
                        NotificationHelper.show(this, "Near-Msg from ${decoded.from}", decoded.text)
                        voiceCmd.speakConfirmation("Message from ${decoded.from}")
                        runOnUiThread {
                            inboxContainer.addView(buildInboxCard(decoded.from, decoded.text, inboxContainer), 0)
                        }
                    }
                }
            },
            onStatus = { msg ->
                if (msg.startsWith("Connected to ") || msg.startsWith("RFCOMM connected to ") || msg.startsWith("Auto-paired")) {
                    NotificationHelper.show(this, "LocQ Connected", msg)
                    voiceCmd.speakConfirmation(msg)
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

        findViewById<MaterialButton>(R.id.discBtn).setOnClickListener { makeDiscoverable() }
        findViewById<MaterialButton>(R.id.cardoAppBtn).setOnClickListener {
            launchCompanionApp(listOf("com.cardo.cardoapp"), "Cardo Connect", statusText)
        }
        findViewById<MaterialButton>(R.id.senaAppBtn).setOnClickListener {
            launchCompanionApp(listOf("com.sena.senamotorcycles", "com.sena.senautility"), "Sena Motorcycles", statusText)
        }
        findViewById<MaterialButton>(R.id.btSettingsBtn).setOnClickListener {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        voiceCmdBtn.setOnClickListener {
            val active = voiceCmd.toggleListening()
            voiceCmdBtn.text = if (active) "Voice Cmd: ON" else "Voice Cmd: OFF"
            voiceCmd.speakConfirmation(if (active) "Voice commands active" else "Voice commands off")
        }

        musicShareBtn.setOnClickListener {
            if (musicShare.sharing) {
                musicShare.stop()
                musicShareBtn.text = "Share Music"
                voiceCmd.speakConfirmation("Music sharing stopped")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjLauncher.launch(mgr.createScreenCaptureIntent())
            } else {
                musicShare.startCapture(null, "Local Media")
                musicShareBtn.text = "Stop Music"
                voiceCmd.speakConfirmation("Music share active")
            }
        }

        duckSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                duckLabel.text = "Partial Mute / Audio Ducking: $progress%"
                musicShare.setPartialMutePercent(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<MaterialButton>(R.id.ansCallBtn).setOnClickListener {
            val r = LocQCallListener.answerCall(this)
            statusText.text = r
            voiceCmd.speakConfirmation(r)
        }
        findViewById<MaterialButton>(R.id.rejCallBtn).setOnClickListener {
            val r = LocQCallListener.rejectCall(this)
            statusText.text = r
            voiceCmd.speakConfirmation(r)
        }
        findViewById<MaterialButton>(R.id.muteCallBtn).setOnClickListener {
            callMuted = !callMuted
            LocQCallListener.setCallMute(this, callMuted)
            voiceCmd.speakConfirmation(if (callMuted) "Call muted" else "Call unmuted")
        }
        findViewById<MaterialButton>(R.id.shareCallBtn).setOnClickListener {
            callSharing = !callSharing
            voiceCmd.speakConfirmation(if (callSharing) "Call sharing active" else "Call sharing off")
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
                voiceCmd.speakConfirmation("Joined DMC channel $dmcChannel")
            } else {
                voice.stop()
                dmcBtn.text = "Join DMC"
                dmcBadge.text = "IDLE"
                dmcBadge.setTextColor(Color.parseColor("#94A3B8"))
                audioMeter.setAudioLevel(0f, false)
                voiceCmd.speakConfirmation("Left DMC")
            }
        }
        muteBtn.setOnClickListener {
            voice.muted = !voice.muted
            muteBtn.text = if (voice.muted) "Mic: MUTED" else "Mic: LIVE"
            voiceCmd.speakConfirmation(if (voice.muted) "Microphone muted" else "Microphone live")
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
                statusText.text = "Tap a device above to connect first."
            }
        }

        NotificationHelper.ensureChannel(this)
        requestAllPermissions()
        bt.startServer()
        OtaUpdater.checkAndInstall(this, notifyOnlyIfAvailable = true) { msg ->
            runOnUiThread { statusText.text = msg }
        }
    }

    private fun handleVoiceCommand(
        phrase: String,
        statusText: TextView,
        dmcBtn: MaterialButton,
        muteBtn: MaterialButton,
        musicShareBtn: MaterialButton
    ) {
        val l = phrase.lowercase()
        statusText.text = "Voice Cmd: \"$phrase\""
        when {
            l.contains("answer") || l.contains("accept") -> voiceCmd.speakConfirmation(LocQCallListener.answerCall(this))
            l.contains("reject") || l.contains("decline") -> voiceCmd.speakConfirmation(LocQCallListener.rejectCall(this))
            l.contains("partial mute") || l.contains("duck") -> {
                musicShare.setPartialMutePercent(30)
                voiceCmd.speakConfirmation("Partial mute 30 percent")
            }
            l.contains("unmute") -> {
                voice.muted = false
                LocQCallListener.setCallMute(this, false)
                musicShare.setPartialMutePercent(100)
                muteBtn.text = "Mic: LIVE"
                voiceCmd.speakConfirmation("Unmuted")
            }
            l.contains("mute") -> {
                voice.muted = true
                LocQCallListener.setCallMute(this, true)
                muteBtn.text = "Mic: MUTED"
                voiceCmd.speakConfirmation("Muted")
            }
            l.contains("share music") -> musicShareBtn.performClick()
            l.contains("stop music") -> if (musicShare.sharing) musicShareBtn.performClick()
            l.contains("join dmc") -> if (!dmcActive) dmcBtn.performClick()
            l.contains("scan") -> bt.scan(true)
        }
    }

    private fun renderCategorizedPeers(
        peers: List<BtPeer>,
        container: LinearLayout,
        activePeerLabel: TextView
    ) {
        container.removeAllViews()
        val categories = listOf(
            "intercom_dmc" to "Intercom / DMC (Cardo / Sena)",
            "locq_mesh" to "LocQ Mesh Nodes",
            "audio_headset" to "Earpiece / Speaker w/ Mic"
        )
        categories.forEach { (key, title) ->
            val group = peers.filter { it.kind == key }
            if (group.isNotEmpty()) {
                container.addView(TextView(this).apply {
                    text = "$title (${group.size})"
                    setTextColor(Color.parseColor("#06B6D4"))
                    textSize = 12f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(4, 14, 4, 8)
                })
                group.forEach { p -> container.addView(buildPeerCard(p, activePeerLabel)) }
            }
        }
    }

    private fun launchCompanionApp(packages: List<String>, appName: String, statusText: TextView) {
        for (pkg in packages) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                startActivity(launch)
                statusText.text = "Opened $appName — link group, then return to LocQ"
                voiceCmd.speakConfirmation("Opening $appName")
                return
            }
        }
        statusText.text = "$appName not installed; opening Bluetooth Settings"
        startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    private fun buildPeerCard(p: BtPeer, activePeerLabel: TextView): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(26, 20, 26, 20)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (p.connected) "#0D241C" else "#0C1320"))
                setStroke(2, Color.parseColor(if (p.connected) "#10B981" else "#1E293B"))
                cornerRadius = 24f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 }
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = "${p.name} [${p.kind}]"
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
                activePeerLabel.text = "Target: ${p.name} (${p.kind})"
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
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1A2E"))
                setStroke(2, Color.parseColor("#3B82F6"))
                cornerRadius = 22f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
        }
        card.addView(TextView(this).apply {
            text = "$from: $body"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        card.addView(MaterialButton(this).apply {
            text = "Burn"
            textSize = 11f
            cornerRadius = 16
            setBackgroundColor(Color.parseColor("#EF4444"))
            setOnClickListener { container.removeView(card) }
        })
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
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS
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
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
    }

    override fun onDestroy() {
        musicShare.stop()
        voiceCmd.destroy()
        voice.stop()
        bt.stop()
        super.onDestroy()
    }
}
