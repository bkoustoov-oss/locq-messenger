package com.locq.messenger

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import androidx.core.app.NotificationCompat

class LocQMeshService : Service() {

    companion object {
        const val CHANNEL_ID = "locq_mesh_fg_service"
        const val ACTION_HELMET_CMD = "com.locq.messenger.HELMET_CMD"
        const val ACTION_AUTO_TICK = "com.locq.messenger.AUTO_TICK"
        const val EXTRA_CMD = "cmd"
        private const val NOTIF_ID = 4242

        fun start(context: Context, statusText: String = "DMC, Open Mesh, FM & Voice active") {
            val intent = Intent(context, LocQMeshService::class.java).putExtra("status", statusText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaSession: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val autoTickRunnable = object : Runnable {
        override fun run() {
            sendBroadcast(Intent(ACTION_AUTO_TICK).setPackage(packageName))
            handler.postDelayed(this, 18000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        acquireWakeLock()
        initMediaSession()
        handler.postDelayed(autoTickRunnable, 15000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val status = intent?.getStringExtra("status")
            ?: "DMC, Open Mesh, FM & Voice running (screen-off ready)"
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("LocQ Mesh & FM Active")
            .setContentText(status)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_STICKY
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocQ::MeshWakeLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun initMediaSession() {
        mediaSession = MediaSession(this, "LocQHelmetSession").apply {
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    )
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                    .build()
            )
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val ev = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    if (ev != null && ev.action == KeyEvent.ACTION_DOWN) {
                        when (ev.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_NEXT -> sendHelmetCmd("next station")
                            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> sendHelmetCmd("previous station")
                            KeyEvent.KEYCODE_MEDIA_PLAY -> sendHelmetCmd("play radio")
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> sendHelmetCmd("stop radio")
                            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                                sendHelmetCmd("voice trigger")
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }

                override fun onPlay() = sendHelmetCmd("play radio")
                override fun onPause() = sendHelmetCmd("stop radio")
                override fun onSkipToNext() = sendHelmetCmd("next station")
                override fun onSkipToPrevious() = sendHelmetCmd("previous station")
            })
            isActive = true
        }
    }

    private fun sendHelmetCmd(cmd: String) {
        sendBroadcast(
            Intent(ACTION_HELMET_CMD)
                .setPackage(packageName)
                .putExtra(EXTRA_CMD, cmd)
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "LocQ Screen-Off Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Bluetooth Mesh, DMC Bridge, FM Radio & Voice active when screen is off"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoTickRunnable)
        mediaSession?.isActive = false
        mediaSession?.release()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
