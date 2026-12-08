package com.locq.messenger

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat

/**
 * Intercepts incoming/active call notifications from WhatsApp, Telegram, Signal,
 * and other VoIP apps so calls can be answered, rejected, muted, or shared via
 * LocQ UI and Voice Commands, alongside cellular SIM calls via TelecomManager.
 */
class LocQCallListener : NotificationListenerService() {
    companion object {
        @Volatile var activeCallSource: String = "SIM"
        @Volatile var activeCaller: String = ""
        @Volatile var answerAction: PendingIntent? = null
        @Volatile var rejectAction: PendingIntent? = null
        var onCallEvent: ((String, String, String) -> Unit)? = null

        @SuppressLint("MissingPermission")
        fun answerCall(context: Context): String {
            answerAction?.let { pi ->
                try {
                    pi.send()
                    return "Answered $activeCallSource call"
                } catch (_: Exception) {}
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)
                == PackageManager.PERMISSION_GRANTED
            ) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                tm.acceptRingingCall()
                return "Answered SIM call"
            }
            return "Grant Phone / Notification access to answer calls"
        }

        @SuppressLint("MissingPermission")
        fun rejectCall(context: Context): String {
            rejectAction?.let { pi ->
                try {
                    pi.send()
                    return "Rejected $activeCallSource call"
                } catch (_: Exception) {}
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS)
                == PackageManager.PERMISSION_GRANTED
            ) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                tm.endCall()
                return "Ended SIM call"
            }
            return "Grant Phone / Notification access to reject calls"
        }

        fun setCallMute(context: Context, muted: Boolean) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isMicrophoneMute = muted
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (n.category == Notification.CATEGORY_CALL) {
            val pkg = sbn.packageName ?: ""
            activeCallSource = when {
                pkg.contains("whatsapp") -> "WhatsApp"
                pkg.contains("telegram") -> "Telegram"
                pkg.contains("signal") -> "Signal"
                else -> "VoIP"
            }
            activeCaller = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "Caller"
            answerAction = null
            rejectAction = null
            n.actions?.forEach { act ->
                val title = act.title?.toString()?.lowercase() ?: ""
                if (title.contains("answer") || title.contains("accept")) answerAction = act.actionIntent
                if (title.contains("decline") || title.contains("reject") || title.contains("hang")) rejectAction = act.actionIntent
            }
            onCallEvent?.invoke(activeCallSource, activeCaller, "ringing")
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.notification?.category == Notification.CATEGORY_CALL) {
            answerAction = null
            rejectAction = null
            onCallEvent?.invoke(activeCallSource, "", "idle")
        }
    }
}
