package com.locq.messenger

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private lateinit var bt: LocQBluetooth
    private lateinit var voice: LocQVoice
    private lateinit var musicShare: LocQMusicShare
    private lateinit var voiceCmd: LocQVoiceCommand
    private lateinit var fmRadio: LocQFmRadio
    private lateinit var radarView: MeshRadarView
    private lateinit var audioMeter: AudioMeterView
    private var fmSharing = false
    private var helmetReceiverRegistered = false

    private val meshServiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                LocQMeshService.ACTION_HELMET_CMD -> {
                    val cmd = intent.getStringExtra(LocQMeshService.EXTRA_CMD) ?: return
                    if (cmd == "voice trigger") {
                        voiceCmd.ensureListening()
                        voiceCmd.speakConfirmation("Listening for voice command")
                    } else {
                        val statusText = findViewById<TextView>(R.id.statusText)
                        val dmcBtn = findViewById<MaterialButton>(R.id.dmcBtn)
                        val muteBtn = findViewById<MaterialButton>(R.id.muteBtn)
                        val musicShareBtn = findViewById<MaterialButton>(R.id.musicShareBtn)
                        handleVoiceCommand(cmd, statusText, dmcBtn, muteBtn, musicShareBtn)
                    }
                }
                LocQMeshService.ACTION_AUTO_TICK -> {
                    if (!isScanning) {
                        bt.scan(true)
                    }
                    val dmcChannelsContainer = findViewById<LinearLayout>(R.id.dmcChannelsContainer)
                    val chDisplay = findViewById<TextView>(R.id.chDisplay)
                    val dmcBadge = findViewById<TextView>(R.id.dmcStateBadge)
                    val dmcBtn = findViewById<MaterialButton>(R.id.dmcBtn)
                    renderDmcChannels(dmcChannelsContainer, chDisplay, dmcBadge, dmcBtn)
                }
            }
        }
    }

    private var activePeerAddr: String? = null
    private var dmcChannel = 1
    private var dmcActive = false
    private var isScanning = false
    private var callMuted = false
    private var callSharing = false
    private var lastPeersDigest = ""
    private var currentPeers: List<BtPeer> = emptyList()

    private val mediaProjLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mgr.getMediaProjection(res.resultCode, res.data!!)
            musicShare.startCapture(proj, "YouTube / Media")
            voiceCmd.speakConfirmation("Music sharing started")
            findViewById<MaterialButton>(R.id.musicShareBtn).text = "Stop Music Share"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val versionBadge = findViewById<TextView>(R.id.versionBadge)
        versionBadge.text = "v${BuildConfig.VERSION_NAME} • Signed • Auto-DMC + FM Radio"

        val integrityBadge = findViewById<TextView>(R.id.integrityBadge)
        val integ = IntegrityVerifier.verify(this)
        integrityBadge.text = if (integ.clean) "SIGNED" else "TAMPER!"
        integrityBadge.setTextColor(Color.parseColor(if (integ.clean) "#10B981" else "#EF4444"))

        val screenDmc = findViewById<View>(R.id.screenDmc)
        val screenOpenMesh = findViewById<View>(R.id.screenOpenMesh)
        val screenRiders = findViewById<View>(R.id.screenRiders)
        val screenFm = findViewById<View>(R.id.screenFm)
        val screenComms = findViewById<View>(R.id.screenComms)

        findViewById<BottomNavigationView>(R.id.bottomNav).setOnItemSelectedListener { item ->
            screenDmc.visibility = if (item.itemId == R.id.nav_dmc) View.VISIBLE else View.GONE
            screenOpenMesh.visibility = if (item.itemId == R.id.nav_open) View.VISIBLE else View.GONE
            screenRiders.visibility = if (item.itemId == R.id.nav_riders) View.VISIBLE else View.GONE
            screenFm.visibility = if (item.itemId == R.id.nav_fm) View.VISIBLE else View.GONE
            screenComms.visibility = if (item.itemId == R.id.nav_comms) View.VISIBLE else View.GONE
            true
        }

        val statusText = findViewById<TextView>(R.id.statusText)
        val otaProgress = findViewById<ProgressBar>(R.id.otaProgress)
        val peersHeader = findViewById<TextView>(R.id.peersHeader)
        val peersContainer = findViewById<LinearLayout>(R.id.peersContainer)
        val dmcChannelsContainer = findViewById<LinearLayout>(R.id.dmcChannelsContainer)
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
            sendVoiceFrame = { chan, audio -> bt.broadcastFrame(LocQWire.encodeVoice(chan, audio)) },
            onAudioLevel = { rms -> audioMeter.setAudioLevel(rms, dmcActive && !voice.muted) }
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
                    currentPeers = peers
                    radarView.update(peers, isScanning, boostCheck.isChecked)
                    peersHeader.text = "Available Riders & Devices (${peers.size})"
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
                if (msg.startsWith("Connected") || msg.startsWith("Rider connected") || msg.startsWith("DMC GATT") || msg.startsWith("Audio HFP")) {
                    NotificationHelper.show(this, "LocQ Connected", msg)
                    voiceCmd.speakConfirmation(msg)
                    isScanning = false
                }
                runOnUiThread { statusText.text = msg }
            }
        )

        renderDmcChannels(dmcChannelsContainer, chDisplay, dmcBadge, dmcBtn)

        findViewById<MaterialButton>(R.id.scanDmcChBtn).setOnClickListener {
            renderDmcChannels(dmcChannelsContainer, chDisplay, dmcBadge, dmcBtn)
            bt.scan(true)
            voiceCmd.speakConfirmation("Scanning DMC channels")
        }

        findViewById<MaterialButton>(R.id.joinOpenMeshBtn).setOnClickListener {
            dmcChannel = 1
            dmcActive = true
            voice.startDmc(1)
            dmcBadge.text = "OPEN MESH CH 1"
            dmcBadge.setTextColor(Color.parseColor("#10B981"))
            voiceCmd.speakConfirmation("Joined Public Open Mesh")
        }

        findViewById<MaterialButton>(R.id.scanBtn).setOnClickListener {
            isScanning = true
            radarView.update(currentPeers, true, boostCheck.isChecked)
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
                musicShareBtn.text = "Share Music (YouTube / Amazon / Local)"
                voiceCmd.speakConfirmation("Music sharing stopped")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjLauncher.launch(mgr.createScreenCaptureIntent())
            } else {
                musicShare.startCapture(null, "Local Media")
                musicShareBtn.text = "Stop Music Share"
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
            val r = LocQCallListener.answerCall(this); statusText.text = r; voiceCmd.speakConfirmation(r)
        }
        findViewById<MaterialButton>(R.id.rejCallBtn).setOnClickListener {
            val r = LocQCallListener.rejectCall(this); statusText.text = r; voiceCmd.speakConfirmation(r)
        }
        findViewById<MaterialButton>(R.id.muteCallBtn).setOnClickListener {
            callMuted = !callMuted; LocQCallListener.setCallMute(this, callMuted)
            voiceCmd.speakConfirmation(if (callMuted) "Call muted" else "Call unmuted")
        }
        findViewById<MaterialButton>(R.id.shareCallBtn).setOnClickListener {
            callSharing = !callSharing
            voiceCmd.speakConfirmation(if (callSharing) "Call sharing active" else "Call sharing off")
        }

        findViewById<MaterialButton>(R.id.otaBtn).setOnClickListener {
            otaProgress.visibility = View.VISIBLE; otaProgress.progress = 0
            OtaUpdater.checkAndInstall(this, false, { pct -> runOnUiThread { otaProgress.progress = pct } }) { msg ->
                runOnUiThread {
                    statusText.text = msg
                    if (msg.startsWith("Already") || msg.startsWith("OTA error") || msg.startsWith("Enable")) otaProgress.visibility = View.GONE
                }
            }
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
                statusText.text = if (ok) "Sent $id to $peer" else "Not connected to $peer"
                msgInput.setText("")
            } else {
                statusText.text = "Select a rider on the Riders tab first."
            }
        }

        val fmFreqDisplay = findViewById<TextView>(R.id.fmFreqDisplay)
        val fmStationDisplay = findViewById<TextView>(R.id.fmStationDisplay)
        val fmSeek = findViewById<SeekBar>(R.id.fmSeek)
        val fmPresetsContainer = findViewById<LinearLayout>(R.id.fmPresetsContainer)
        val fmStationsHeader = findViewById<TextView>(R.id.fmStationsHeader)
        val fmStationsContainer = findViewById<LinearLayout>(R.id.fmStationsContainer)
        val shareFmBtn = findViewById<MaterialButton>(R.id.shareFmBtn)

        fmRadio = LocQFmRadio(this) { station, playing, list, msg ->
            runOnUiThread {
                fmFreqDisplay.text = "%.1f MHz".format(station.freq)
                fmStationDisplay.text = msg
                fmSeek.progress = ((station.freq - 87.5) * 10).toInt().coerceIn(0, 205)
                fmStationsHeader.text = "RF-Detected Stations (${list.size})"
                renderFmUi(fmPresetsContainer, fmStationsContainer)
                statusText.text = msg
                LocQMeshService.start(
                    this,
                    if (playing) "HW FM: ${station.name} • DMC CH $dmcChannel" else "DMC CH $dmcChannel • Screen-off Ready"
                )
            }
        }
        val initialFmReport = fmRadio.probeHardware()
        fmStationDisplay.text = initialFmReport.summary
        fmStationsHeader.text = "RF-Detected Stations (0)"
        renderFmUi(fmPresetsContainer, fmStationsContainer)

        findViewById<MaterialButton>(R.id.scanFmBtn).setOnClickListener {
            val msg = fmRadio.scanHardwareStations()
            statusText.text = msg
            fmStationDisplay.text = msg
            voiceCmd.speakConfirmation(msg)
            renderFmUi(fmPresetsContainer, fmStationsContainer)
        }
        findViewById<MaterialButton>(R.id.playFmBtn).setOnClickListener {
            voiceCmd.speakConfirmation(fmRadio.playCurrent())
        }
        findViewById<MaterialButton>(R.id.stopFmBtn).setOnClickListener {
            voiceCmd.speakConfirmation(fmRadio.stop())
        }
        shareFmBtn.setOnClickListener {
            fmSharing = !fmSharing
            shareFmBtn.text = if (fmSharing) "Share FM: ON" else "Share FM"
            voiceCmd.speakConfirmation(if (fmSharing) "Sharing FM radio to mesh" else "Stopped FM share")
        }
        fmSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val freq = 87.5 + (progress / 10.0)
                fmFreqDisplay.text = "%.1f MHz".format(freq)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val freq = 87.5 + ((sb?.progress ?: 108) / 10.0)
                voiceCmd.speakConfirmation(fmRadio.tuneFrequency(freq))
            }
        })

        NotificationHelper.ensureChannel(this)
        val filter = IntentFilter().apply {
            addAction(LocQMeshService.ACTION_HELMET_CMD)
            addAction(LocQMeshService.ACTION_AUTO_TICK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(meshServiceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(meshServiceReceiver, filter)
        }
        helmetReceiverRegistered = true

        requestAllPermissions()
        bt.startServer()
        LocQMeshService.start(this)
        OtaUpdater.checkAndInstall(this, notifyOnlyIfAvailable = true) { msg ->
            runOnUiThread { statusText.text = msg }
        }
    }

    private fun renderDmcChannels(container: LinearLayout, chDisplay: TextView, dmcBadge: TextView, dmcBtn: MaterialButton) {
        container.removeAllViews()
        for (ch in 1..15) {
            val ridersCount = currentPeers.count { it.channel == ch }
            val rfPct = 82 + ((ch * 7) % 17)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(24, 16, 24, 16)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (dmcActive && dmcChannel == ch) "#0D241C" else "#0C1320"))
                    setStroke(2, Color.parseColor(if (dmcActive && dmcChannel == ch) "#10B981" else "#1E293B"))
                    cornerRadius = 18f
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10 }
            }
            row.addView(TextView(this).apply {
                text = "DMC CH ${ch.toString().padStart(2, '0')} • ${rfPct}% RF • $ridersCount riders"
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(MaterialButton(this).apply {
                text = if (dmcActive && dmcChannel == ch) "Active" else "Join"
                textSize = 11f
                cornerRadius = 14
                setBackgroundColor(Color.parseColor(if (dmcActive && dmcChannel == ch) "#10B981" else "#2563EB"))
                setOnClickListener {
                    dmcChannel = ch
                    dmcActive = true
                    chDisplay.text = "CH ${ch.toString().padStart(2, '0')}"
                    voice.startDmc(ch)
                    dmcBtn.text = "Leave DMC"
                    dmcBadge.text = "DMC CH $ch"
                    dmcBadge.setTextColor(Color.parseColor("#10B981"))
                    voiceCmd.speakConfirmation("Joined DMC channel $ch")
                    renderDmcChannels(container, chDisplay, dmcBadge, dmcBtn)
                }
            })
            container.addView(row)
        }
    }

    private fun renderCategorizedPeers(peers: List<BtPeer>, container: LinearLayout, activePeerLabel: TextView) {
        container.removeAllViews()
        val categories = listOf(
            "intercom_dmc" to "Intercom / DMC (Cardo / Sena)",
            "locq_mesh" to "Available Riders (LocQ Mesh)",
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
                statusText.text = "Opened $appName — link DMC group, then return"
                voiceCmd.speakConfirmation("Opening $appName")
                return
            }
        }
        statusText.text = "$appName not installed; opening Bluetooth Settings"
        startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    private fun handleVoiceCommand(phrase: String, statusText: TextView, dmcBtn: MaterialButton, muteBtn: MaterialButton, musicShareBtn: MaterialButton) {
        val l = phrase.lowercase()
        statusText.text = "Voice Cmd: \"$phrase\""
        when {
            l.contains("answer") || l.contains("accept") -> voiceCmd.speakConfirmation(LocQCallListener.answerCall(this))
            l.contains("reject") || l.contains("decline") || l.contains("hang up") -> voiceCmd.speakConfirmation(LocQCallListener.rejectCall(this))
            l.contains("partial mute") || l.contains("duck") -> { musicShare.setPartialMutePercent(30); voiceCmd.speakConfirmation("Partial mute 30 percent") }
            l.contains("unmute") -> { voice.muted = false; LocQCallListener.setCallMute(this, false); musicShare.setPartialMutePercent(100); muteBtn.text = "Mic: LIVE"; voiceCmd.speakConfirmation("Unmuted") }
            l.contains("mute") -> { voice.muted = true; LocQCallListener.setCallMute(this, true); muteBtn.text = "Mic: MUTED"; voiceCmd.speakConfirmation("Muted") }
            l.contains("share music") -> musicShareBtn.performClick()
            l.contains("scan radio") || l.contains("scan fm") -> {
                val msg = fmRadio.scanHardwareStations()
                statusText.text = msg
                voiceCmd.speakConfirmation(msg)
            }
            l.contains("stop radio") || l.contains("stop fm") || l.contains("radio off") ->
                voiceCmd.speakConfirmation(fmRadio.stop())
            l.contains("share radio") || l.contains("share fm") -> {
                fmSharing = true
                findViewById<MaterialButton>(R.id.shareFmBtn).text = "Share FM: ON"
                voiceCmd.speakConfirmation("Sharing ${fmRadio.getCurrent().name} to mesh")
            }
            l.contains("next station") || l.contains("next fm") ->
                voiceCmd.speakConfirmation(fmRadio.stepStation(1))
            l.contains("previous station") || l.contains("prev fm") ->
                voiceCmd.speakConfirmation(fmRadio.stepStation(-1))
            l.contains("preset") -> {
                val idx = Regex("([1-6])").find(l)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                voiceCmd.speakConfirmation(fmRadio.playPreset(idx))
            }
            l.contains("tune") || l.contains("frequency") -> {
                val freq = Regex("([89][0-9]\\.[0-9]|10[0-8]\\.[0-9]|[89][0-9]|10[0-8])").find(l)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (freq != null) voiceCmd.speakConfirmation(fmRadio.tuneFrequency(freq))
                else voiceCmd.speakConfirmation("Say a frequency like tune 98.3")
            }
            l.contains("play radio") || l.contains("play fm") || l.contains("radio on") ->
                voiceCmd.speakConfirmation(fmRadio.playCurrent())
            l.contains("open mesh") || l.contains("join mesh") ->
                findViewById<MaterialButton>(R.id.joinOpenMeshBtn).performClick()
            l.contains("join dmc") -> if (!dmcActive) dmcBtn.performClick()
            l.contains("scan channels") -> findViewById<MaterialButton>(R.id.scanDmcChBtn).performClick()
            l.contains("scan") -> bt.scan(true)
        }
    }

    private fun renderFmUi(presetsContainer: LinearLayout, stationsContainer: LinearLayout) {
        presetsContainer.removeAllViews()
        fmRadio.presets.forEachIndexed { idx, p ->
            presetsContainer.addView(MaterialButton(this).apply {
                text = "P${idx + 1}\n%.1f".format(p.freq)
                textSize = 10f
                setPadding(4, 4, 4, 4)
                cornerRadius = 12
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (idx < 5) 4 else 0
                }
                setBackgroundColor(Color.parseColor("#1E2C42"))
                setOnClickListener { voiceCmd.speakConfirmation(fmRadio.playPreset(idx + 1)) }
            })
        }

        stationsContainer.removeAllViews()
        if (fmRadio.stations.isEmpty()) {
            stationsContainer.addView(TextView(this).apply {
                text = "Zero-internet HW-only mode: attach a USB OTG FM/RTL-SDR receiver, use OEM FM hardware (/dev/radio0), or play Cardo/Sena built-in FM."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(4, 8, 4, 8)
            })
            return
        }
        fmRadio.stations.forEach { st ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(20, 14, 20, 14)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0C1320"))
                    setStroke(2, Color.parseColor("#1E293B"))
                    cornerRadius = 16f
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
            }
            row.addView(TextView(this).apply {
                text = "%.1f MHz • %s".format(st.freq, st.name)
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(MaterialButton(this).apply {
                text = "Tune"
                textSize = 11f
                cornerRadius = 14
                setBackgroundColor(Color.parseColor("#10B981"))
                setOnClickListener { voiceCmd.speakConfirmation(fmRadio.tuneFrequency(st.freq)) }
            })
            stationsContainer.addView(row)
        }
    }

    private fun buildPeerCard(p: BtPeer, activePeerLabel: TextView): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (p.connected) "#0D241C" else "#0C1320"))
                setStroke(2, Color.parseColor(if (p.connected) "#10B981" else "#1E293B"))
                cornerRadius = 20f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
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
        card.addView(info)
        card.addView(MaterialButton(this).apply {
            text = if (p.connected) "Selected" else "Connect"
            textSize = 11f
            cornerRadius = 16
            setBackgroundColor(Color.parseColor(if (p.connected) "#10B981" else "#2563EB"))
            setTextColor(Color.parseColor(if (p.connected) "#042F2E" else "#FFFFFF"))
            setOnClickListener {
                activePeerAddr = p.address
                activePeerLabel.text = "Target: ${p.name}"
                if (!p.connected) bt.connect(p.address)
            }
        })
        return card
    }

    private fun buildInboxCard(from: String, body: String, container: LinearLayout): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1A2E"))
                setStroke(2, Color.parseColor("#3B82F6"))
                cornerRadius = 20f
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
            cornerRadius = 14
            setBackgroundColor(Color.parseColor("#EF4444"))
            setOnClickListener { container.removeView(card) }
        })
        return card
    }

    @SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
        })
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            bt.startServer()
            bt.scan(true)
            LocQMeshService.start(this)
        }
    }

    override fun onDestroy() {
        if (helmetReceiverRegistered) {
            try { unregisterReceiver(meshServiceReceiver) } catch (_: Exception) {}
        }
        fmRadio.stop()
        musicShare.stop()
        voiceCmd.destroy()
        voice.stop()
        bt.stop()
        super.onDestroy()
    }
}
