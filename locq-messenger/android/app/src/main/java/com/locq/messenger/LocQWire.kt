package com.locq.messenger

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

object LocQWire {
    private val MAGIC = byteArrayOf('L'.code.toByte(), 'Q'.code.toByte())
    const val VER: Byte = 1
    const val TYPE_MSG: Byte = 1
    const val TYPE_ACK: Byte = 2
    const val TYPE_VOICE: Byte = 3
    const val TYPE_MEDIA: Byte = 5
    const val TYPE_CALL: Byte = 6

    data class VoiceFrame(val channel: Int, val audio: ByteArray)
    data class MediaFrame(val channel: Int, val audio: ByteArray)
    data class CallFrame(val channel: Int, val audio: ByteArray)
    data class TextFrame(val id: String, val from: String, val text: String)

    fun encodeVoice(channel: Int, audio: ByteArray): ByteArray = encodeAudio(TYPE_VOICE, channel, audio)
    fun encodeMedia(channel: Int, audio: ByteArray): ByteArray = encodeAudio(TYPE_MEDIA, channel, audio)
    fun encodeCallAudio(channel: Int, audio: ByteArray): ByteArray = encodeAudio(TYPE_CALL, channel, audio)

    private fun encodeAudio(type: Byte, channel: Int, audio: ByteArray): ByteArray {
        val out = ByteArray(5 + audio.size)
        out[0] = MAGIC[0]; out[1] = MAGIC[1]; out[2] = VER; out[3] = type
        out[4] = (channel and 0xFF).toByte()
        System.arraycopy(audio, 0, out, 5, audio.size)
        return out
    }

    fun encodeAck(msgId: String): ByteArray {
        val idBytes = msgId.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(4 + idBytes.size)
        out[0] = MAGIC[0]; out[1] = MAGIC[1]; out[2] = VER; out[3] = TYPE_ACK
        System.arraycopy(idBytes, 0, out, 4, idBytes.size)
        return out
    }

    fun encodeSimpleText(id: String, from: String, text: String): ByteArray {
        val body = "$id\u0000$from\u0000$text".toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(4 + body.size)
        out[0] = MAGIC[0]; out[1] = MAGIC[1]; out[2] = VER; out[3] = TYPE_MSG
        System.arraycopy(body, 0, out, 4, body.size)
        return out
    }

    fun decode(frame: ByteArray): Any? {
        if (frame.size < 4 || frame[0] != MAGIC[0] || frame[1] != MAGIC[1] || frame[2] != VER) return null
        return when (frame[3]) {
            TYPE_VOICE -> if (frame.size >= 5) VoiceFrame(frame[4].toInt() and 0xFF, frame.copyOfRange(5, frame.size)) else null
            TYPE_MEDIA -> if (frame.size >= 5) MediaFrame(frame[4].toInt() and 0xFF, frame.copyOfRange(5, frame.size)) else null
            TYPE_CALL  -> if (frame.size >= 5) CallFrame(frame[4].toInt() and 0xFF, frame.copyOfRange(5, frame.size)) else null
            TYPE_ACK   -> String(frame, 4, frame.size - 4, StandardCharsets.UTF_8)
            TYPE_MSG   -> {
                val parts = String(frame, 4, frame.size - 4, StandardCharsets.UTF_8).split('\u0000', limit = 3)
                if (parts.size == 3) TextFrame(parts[0], parts[1], parts[2]) else null
            }
            else -> null
        }
    }

    fun frameWithLength(payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(4 + payload.size)
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }
}
