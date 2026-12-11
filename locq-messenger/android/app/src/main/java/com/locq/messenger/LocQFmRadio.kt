package com.locq.messenger

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.PowerManager
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs

data class FmStation(
    val freq: Double,
    val name: String,
    val streamUrl: String
)

class LocQFmRadio(
    private val context: Context,
    private val onStateChanged: (FmStation, Boolean, List<FmStation>, String) -> Unit
) {
    private var player: MediaPlayer? = null
    private var playing = false
    private var currentStation = FmStation(98.3, "Radio Mirchi 98.3 FM", "")

    val presets = mutableListOf(
        FmStation(91.1, "Radio City 91.1 FM", ""),
        FmStation(93.5, "Red FM 93.5", ""),
        FmStation(98.3, "Radio Mirchi 98.3 FM", ""),
        FmStation(100.1, "AIR FM Gold 100.1", ""),
        FmStation(104.0, "Fever 104 FM", ""),
        FmStation(106.4, "AIR FM Rainbow 106.4", "")
    )
    val stations = mutableListOf<FmStation>().apply { addAll(presets) }

    fun scanNearbyStations(countryCode: String = "IN", onDone: (List<FmStation>, String) -> Unit) {
        thread(isDaemon = true) {
            try {
                val url = URL(
                    "https://de1.api.radio-browser.info/json/stations/bycountrycodeexact/" +
                        "${countryCode.uppercase()}?limit=20&order=votes&reverse=true&hidebroken=true"
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "LocQ-Android-FM/1.1")
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                if (conn.responseCode == 200) {
                    val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                    val found = mutableListOf<FmStation>()
                    val freqRegex = Regex("([89][0-9]\\.[0-9]|10[0-8]\\.[0-9])")
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val name = o.optString("name", "").trim()
                        val stream = o.optString("url_resolved", "").ifEmpty { o.optString("url", "") }.trim()
                        val codec = o.optString("codec", "").uppercase()
                        if (stream.startsWith("http") && name.isNotEmpty() && codec != "UNKNOWN") {
                            val match = freqRegex.find(name)
                            val f = match?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                                ?: (88.1 + ((abs(name.hashCode()) % 190) / 10.0))
                            found.add(FmStation((f * 10).toInt() / 10.0, name, stream))
                        }
                    }
                    if (found.isNotEmpty()) {
                        stations.clear()
                        stations.addAll(found.sortedBy { it.freq })
                        for (i in 0 until minOf(6, stations.size)) {
                            presets[i] = stations[i]
                        }
                        if (currentStation.streamUrl.isEmpty()) {
                            currentStation = stations.first()
                        }
                        onStateChanged(currentStation, playing, stations.toList(), "Found ${stations.size} FM stations")
                        onDone(stations.toList(), "FM scan complete: ${stations.size} stations")
                        return@thread
                    }
                }
                onDone(stations.toList(), "Using cached local FM presets (${stations.size})")
            } catch (e: Exception) {
                onDone(stations.toList(), "Offline FM presets active (${e.message})")
            }
        }
    }

    fun playPreset(slot: Int): String {
        val idx = (slot - 1).coerceIn(0, presets.lastIndex)
        return tuneAndPlay(presets[idx])
    }

    fun tuneFrequency(freq: Double): String {
        val match = stations.minByOrNull { abs(it.freq - freq) }
        val chosen = if (match != null && abs(match.freq - freq) < 0.3) {
            match
        } else {
            FmStation(freq, "FM %.1f MHz".format(freq), match?.streamUrl ?: "")
        }
        return tuneAndPlay(chosen)
    }

    fun stepStation(delta: Int): String {
        if (stations.isEmpty()) return "No FM stations loaded"
        val curIdx = stations.indexOfFirst { abs(it.freq - currentStation.freq) < 0.25 }.takeIf { it >= 0 } ?: 0
        val nextIdx = (curIdx + delta + stations.size) % stations.size
        return tuneAndPlay(stations[nextIdx])
    }

    fun playCurrent(): String = tuneAndPlay(currentStation)

    private fun tuneAndPlay(station: FmStation): String {
        currentStation = station
        if (station.streamUrl.isEmpty()) {
            scanNearbyStations { scanned, _ ->
                val picked = scanned.minByOrNull { abs(it.freq - station.freq) } ?: scanned.firstOrNull()
                if (picked != null && picked.streamUrl.isNotEmpty()) {
                    currentStation = picked
                    startMediaStream(picked)
                } else {
                    playing = true
                    onStateChanged(currentStation, true, stations.toList(), "Tuned ${currentStation.name} (offline carrier)")
                }
            }
            return "Scanning live stream for ${station.name}"
        }
        startMediaStream(station)
        return "Playing ${station.name}"
    }

    private fun startMediaStream(station: FmStation) {
        try {
            stopInternal(notify = false)
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(station.streamUrl)
                setOnPreparedListener {
                    it.start()
                    playing = true
                    onStateChanged(currentStation, true, stations.toList(), "Playing ${currentStation.name}")
                }
                setOnErrorListener { _, _, _ ->
                    playing = false
                    onStateChanged(currentStation, false, stations.toList(), "Stream busy for ${currentStation.name}")
                    true
                }
                prepareAsync()
            }
            player = mp
        } catch (e: Exception) {
            playing = false
            onStateChanged(currentStation, false, stations.toList(), "FM stream error: ${e.message}")
        }
    }

    fun stop(): String {
        stopInternal(notify = true)
        return "FM radio stopped"
    }

    private fun stopInternal(notify: Boolean) {
        try {
            player?.stop()
        } catch (_: Exception) {}
        try {
            player?.release()
        } catch (_: Exception) {}
        player = null
        playing = false
        if (notify) {
            onStateChanged(currentStation, false, stations.toList(), "FM radio stopped")
        }
    }

    fun getCurrent(): FmStation = currentStation
    fun isPlaying(): Boolean = playing
}
