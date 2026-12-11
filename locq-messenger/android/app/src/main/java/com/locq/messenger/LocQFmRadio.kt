package com.locq.messenger

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import java.io.File
import kotlin.math.abs

data class FmStation(
    val freq: Double,
    val name: String,
    val source: String
)

data class FmHardwareReport(
    val hwAvailable: Boolean,
    val mode: String,
    val summary: String,
    val systemFmPackage: String? = null,
    val wiredAntennaPresent: Boolean = false
)

/**
 * Zero-internet Hardware-Only FM Tuner & Receiver Probe.
 * Never streams over HTTP/internet; inspects real device hardware:
 * 1) V4L2 /dev/radio0 & /dev/fm nodes
 * 2) Android RadioManager broadcast HAL
 * 3) OEM System Hardware FM Tuner app + 3.5mm/USB-C wired VHF antenna
 * 4) USB OTG RTL-SDR (RTL2832U) / Si470x hardware FM receiver
 * 5) Cardo / Sena Bluetooth headset built-in hardware FM bridge
 */
class LocQFmRadio(
    private val context: Context,
    private val onStateChanged: (FmStation, Boolean, List<FmStation>, String) -> Unit
) {
    private var active = false
    private var currentStation = FmStation(98.3, "98.3 MHz (HW Tuner)", "hardware")

    val presets = mutableListOf(
        FmStation(91.1, "Preset 1 (91.1)", "preset"),
        FmStation(93.5, "Preset 2 (93.5)", "preset"),
        FmStation(98.3, "Preset 3 (98.3)", "preset"),
        FmStation(100.1, "Preset 4 (100.1)", "preset"),
        FmStation(104.0, "Preset 5 (104.0)", "preset"),
        FmStation(106.4, "Preset 6 (106.4)", "preset")
    )
    val stations = mutableListOf<FmStation>()

    private val oemFmPackages = listOf(
        "com.caf.fmradio",
        "com.miui.fm",
        "com.sec.android.app.fm",
        "com.motorola.fmplayer",
        "com.oneplus.fmradio",
        "com.mediatek.FMRadio",
        "com.sonyericsson.fmradio",
        "com.asus.fmradio",
        "com.nextradioapp.nextradio"
    )

    fun probeHardware(): FmHardwareReport {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outDevices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wiredAntenna = outDevices.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && it.type == AudioDeviceInfo.TYPE_USB_HEADSET)
        }
        val btAudioConnected = outDevices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }

        // 1. Check USB OTG RTL-SDR (0x0BDA:0x2838 / 0x2832) or Silicon Labs Si470x USB FM (0x10C4:0x818A)
        val usbMgr = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        val sdrUsb = usbMgr?.deviceList?.values?.firstOrNull { dev ->
            (dev.vendorId == 0x0BDA && (dev.productId == 0x2838 || dev.productId == 0x2832)) ||
                (dev.vendorId == 0x10C4 && dev.productId == 0x818A)
        }
        if (sdrUsb != null) {
            return FmHardwareReport(
                hwAvailable = true,
                mode = "USB_SDR",
                summary = "USB OTG FM/SDR receiver attached (${sdrUsb.productName ?: "RTL/Si470x"}). Ready for zero-internet RF.",
                wiredAntennaPresent = wiredAntenna
            )
        }

        // 2. Check V4L2 /dev/radio0 or /dev/fm kernel node
        val radioNode = listOf("/dev/radio0", "/dev/fm").firstOrNull { File(it).exists() }
        val installedOemFm = oemFmPackages.firstOrNull { pkg ->
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        }

        if (radioNode != null) {
            val readable = File(radioNode).canRead()
            val antMsg = if (wiredAntenna) "Wired VHF antenna connected" else "Plug wired earphones/antenna"
            if (readable) {
                return FmHardwareReport(
                    hwAvailable = true,
                    mode = "V4L2",
                    summary = "Hardware FM IC found ($radioNode). $antMsg.",
                    systemFmPackage = installedOemFm,
                    wiredAntennaPresent = wiredAntenna
                )
            }
            if (installedOemFm != null) {
                return FmHardwareReport(
                    hwAvailable = true,
                    mode = "OEM_FM_APP",
                    summary = "Hardware FM silicon locked to OEM app ($installedOemFm). $antMsg.",
                    systemFmPackage = installedOemFm,
                    wiredAntennaPresent = wiredAntenna
                )
            }
        }

        if (installedOemFm != null) {
            val antMsg = if (wiredAntenna) "Wired antenna OK" else "Wired headset antenna needed for RF"
            return FmHardwareReport(
                hwAvailable = true,
                mode = "OEM_FM_APP",
                summary = "OEM Hardware FM tuner detected ($installedOemFm). $antMsg.",
                systemFmPackage = installedOemFm,
                wiredAntennaPresent = wiredAntenna
            )
        }

        // 3. Check Android Broadcast RadioManager HAL
        try {
            val rm = context.getSystemService("broadcastradio")
            if (rm != null) {
                return FmHardwareReport(
                    hwAvailable = false,
                    mode = "HAL_PRIVILEGED",
                    summary = "BroadcastRadio HAL restricted to system apps on Android ${Build.VERSION.RELEASE}.",
                    wiredAntennaPresent = wiredAntenna
                )
            }
        } catch (_: SecurityException) {
            return FmHardwareReport(
                hwAvailable = false,
                mode = "HAL_PRIVILEGED",
                summary = "Android ${Build.VERSION.RELEASE} restricts RadioManager HAL (privileged permission).",
                wiredAntennaPresent = wiredAntenna
            )
        } catch (_: Exception) {}

        // 4. Cardo / Sena BT headset built-in hardware FM option
        if (btAudioConnected) {
            return FmHardwareReport(
                hwAvailable = false,
                mode = "BT_HEADSET_FM",
                summary = "Phone has no exposed FM chip (/dev/radio0 missing). Use Cardo/Sena headset's built-in HW FM tuner.",
                wiredAntennaPresent = wiredAntenna
            )
        }

        return FmHardwareReport(
            hwAvailable = false,
            mode = "NONE",
            summary = "No FM tuner IC / /dev/radio0 / USB OTG SDR found on ${Build.MODEL}. Attach USB OTG FM/SDR or use Cardo/Sena HW FM.",
            wiredAntennaPresent = wiredAntenna
        )
    }

    fun scanHardwareStations(): String {
        val rep = probeHardware()
        stations.clear()
        if (rep.mode == "OEM_FM_APP" && rep.systemFmPackage != null) {
            active = false
            onStateChanged(currentStation, false, emptyList(), rep.summary)
            return rep.summary
        }
        active = false
        onStateChanged(currentStation, false, emptyList(), rep.summary)
        return rep.summary
    }

    fun launchOemOrBridgeFm(): String {
        val rep = probeHardware()
        if (rep.systemFmPackage != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(rep.systemFmPackage)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return "Opened hardware FM app (${rep.systemFmPackage})"
            }
        }
        onStateChanged(currentStation, false, stations.toList(), rep.summary)
        return rep.summary
    }

    fun playPreset(slot: Int): String {
        val idx = (slot - 1).coerceIn(0, presets.lastIndex)
        return tuneFrequency(presets[idx].freq)
    }

    fun tuneFrequency(freq: Double): String {
        currentStation = FmStation(freq, "FM %.1f MHz".format(freq), "hardware")
        val rep = probeHardware()
        return if (rep.hwAvailable && rep.mode == "OEM_FM_APP") {
            launchOemOrBridgeFm()
        } else {
            active = false
            onStateChanged(currentStation, false, stations.toList(), rep.summary)
            rep.summary
        }
    }

    fun stepStation(delta: Int): String {
        val list = if (stations.isNotEmpty()) stations else presets
        val curIdx = list.indexOfFirst { abs(it.freq - currentStation.freq) < 0.25 }.takeIf { it >= 0 } ?: 0
        val nextIdx = (curIdx + delta + list.size) % list.size
        return tuneFrequency(list[nextIdx].freq)
    }

    fun playCurrent(): String = tuneFrequency(currentStation.freq)

    fun stop(): String {
        active = false
        val rep = probeHardware()
        onStateChanged(currentStation, false, stations.toList(), "FM tuner idle (${rep.mode})")
        return "FM tuner stopped"
    }

    fun getCurrent(): FmStation = currentStation
    fun isPlaying(): Boolean = active
}
