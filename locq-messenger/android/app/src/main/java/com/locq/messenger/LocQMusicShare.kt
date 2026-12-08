package com.locq.messenger

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.view.KeyEvent
import kotlin.concurrent.thread

/**
 * Shares live music audio from YouTube Music, Amazon Music, local players,
 * or any media app over the active Bluetooth/DMC mesh with partial mute/ducking.
 */
class LocQMusicShare(
    private val context: Context,
    private val onMusicFrame: (ByteArray) -> Unit
) {
    private val sampleRate = 16000
    @Volatile var sharing = false
    @Volatile var volumeScale = 1.0f // 0.0 (mute) .. 1.0 (full), supports partial mute
    @Volatile var sourceName = "YouTube Music"
    private var recorder: AudioRecord? = null
    private var projection: MediaProjection? = null

    @SuppressLint("MissingPermission")
    fun startCapture(mediaProjection: MediaProjection?, source: String) {
        sourceName = source
        projection = mediaProjection
        sharing = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaProjection != null) {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)
            recorder = AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            recorder?.startRecording()
            thread(isDaemon = true) {
                val buf = ByteArray(1024)
                while (sharing && recorder != null) {
                    val n = recorder?.read(buf, 0, buf.size) ?: break
                    if (n > 0 && volumeScale > 0.01f) {
                        val scaled = applyGain(buf, n, volumeScale)
                        onMusicFrame(scaled)
                    }
                }
            }
        }
    }

    fun setPartialMutePercent(pct: Int) {
        volumeScale = (pct.coerceIn(0, 100)) / 100f
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, ((maxVol * pct) / 100).coerceAtLeast(0), 0)
    }

    fun toggleMediaPlayPause() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
    }

    fun stop() {
        sharing = false
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        recorder = null
        projection = null
    }

    private fun applyGain(buf: ByteArray, len: Int, gain: Float): ByteArray {
        if (gain >= 0.99f) return buf.copyOf(len)
        val out = buf.copyOf(len)
        var i = 0
        while (i + 1 < len) {
            val s = (((out[i + 1].toInt() shl 8) or (out[i].toInt() and 0xFF)).toShort() * gain).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (s and 0xFF).toByte()
            out[i + 1] = ((s shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }
}
