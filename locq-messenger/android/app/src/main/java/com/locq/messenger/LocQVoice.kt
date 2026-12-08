package com.locq.messenger

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.concurrent.thread

@SuppressLint("MissingPermission")
class LocQVoice(
    private val sendVoiceFrame: (Int, ByteArray) -> Unit,
    private val onAudioLevel: (Float) -> Unit = {}
) {
    private val sampleRate = 16000
    private val minBuf = AudioRecord.getMinBufferSize(
        sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
    ).coerceAtLeast(2048)

    @Volatile var activeChannel: Int = 0 // 0 = idle, 1..15 = DMC channel
    @Volatile var muted: Boolean = false
    @Volatile var pttMode: Boolean = false
    @Volatile var pttPressed: Boolean = false
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null

    fun startDmc(channel: Int) {
        activeChannel = channel
        startAudio()
    }

    fun stop() {
        activeChannel = 0
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        try { player?.stop(); player?.release() } catch (_: Exception) {}
        recorder = null
        player = null
    }

    private fun startAudio() {
        if (recorder != null) return
        player = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        player?.play()

        recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        recorder?.startRecording()

        thread(isDaemon = true) {
            val buf = ByteArray(1024)
            while (activeChannel > 0 && recorder != null) {
                val n = recorder?.read(buf, 0, buf.size) ?: break
                val canTx = !muted && (!pttMode || pttPressed)
                if (n > 0 && canTx) {
                    var sum = 0.0
                    var i = 0
                    while (i + 1 < n) {
                        val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort()
                        sum += s * s
                        i += 2
                    }
                    val rms = kotlin.math.sqrt(sum / (n / 2).coerceAtLeast(1)).toFloat() / 6000f
                    onAudioLevel(rms.coerceIn(0f, 1f))
                    sendVoiceFrame(activeChannel, buf.copyOf(n))
                } else {
                    onAudioLevel(0f)
                }
            }
            onAudioLevel(0f)
        }
    }

    fun playIncoming(channel: Int, audio: ByteArray) {
        if (activeChannel > 0 && channel == activeChannel) {
            player?.write(audio, 0, audio.size)
        }
    }
}
