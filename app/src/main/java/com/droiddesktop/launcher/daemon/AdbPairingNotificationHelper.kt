package com.droiddesktop.launcher.daemon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.droiddesktop.launcher.R

/**
 * Manages the inline-reply Wireless Debugging pairing notifications (`RemoteInput`),
 * using a quiet waiting notification before mDNS discovery and a high-priority heads-up
 * popup once the pairing port is resolved so users never miss the code prompt.
 */
object AdbPairingNotificationHelper {

    const val CHANNEL_WAIT_ID = "droiddesktop_pairing_wait"
    const val CHANNEL_HEADSUP_ID = "droiddesktop_pairing_headsup_v2"
    const val NOTIFICATION_WAIT_ID = 4201
    const val NOTIFICATION_ID = 4202
    const val EXTRA_PAIRING_HOST = "extra_pairing_host"
    const val EXTRA_PAIRING_PORT = "extra_pairing_port"
    const val KEY_TEXT_REPLY = "key_pairing_code_reply"
    const val ACTION_PAIRING_REPLY = "com.droiddesktop.launcher.ACTION_PAIRING_REPLY"

    /**
     * Pure JVM parser accepting either:
     * - `"123456"` (uses [discoveredPort] from mDNS), or
     * - `"37845:123456"` (explicit manual port override for HiOS/XOS/restricted mDNS).
     *
     * Returns `(port, sixDigitCode)` or `null` when port/code is missing or invalid.
     */
    fun parsePairingReply(raw: String, discoveredPort: Int?): Pair<Int, String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val port: Int
        val rawCode: String
        if (trimmed.contains(':')) {
            val parts = trimmed.split(':')
            if (parts.size != 2) return null
            port = parts[0].trim().toIntOrNull() ?: return null
            rawCode = parts[1]
        } else {
            port = discoveredPort ?: return null
            rawCode = trimmed
        }

        val cleanCode = rawCode.trim().filterNot { it.isWhitespace() || it == '-' }
        if (port !in 1..65535 || cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            return null
        }
        return port to cleanCode
    }

    fun showWaitingNotification(context: Context) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureWaitChannel(appContext, nm)

        val title = appContext.getString(R.string.pairing_wait_title)
        val text = appContext.getString(R.string.pairing_wait_text)

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Manual PORT:KODE")
            .build()

        val replyIntent = Intent(appContext, AdbPairingReplyReceiver::class.java).apply {
            action = ACTION_PAIRING_REPLY
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_WAIT_ID,
            replyIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val replyAction = NotificationCompat.Action.Builder(
            0,
            "Manual PORT:KODE",
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_WAIT_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(replyAction)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()

        runCatching {
            nm.notify(NOTIFICATION_WAIT_ID, notification)
        }
    }

    fun showPairingCodeHeadsUp(
        context: Context,
        host: String,
        port: Int,
        errorPrefix: String? = null
    ) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.cancel(NOTIFICATION_WAIT_ID)
            nm.cancel(NOTIFICATION_ID)
        }
        ensureHeadsUpChannel(appContext, nm)

        val title = errorPrefix ?: "Layanan penyandingan ditemukan (Port $port)"
        val text = "Ketuk 'Masukkan Kode' lalu ketik 6 digit yang tampil di layar"

        val replyIntent = Intent(appContext, AdbPairingReplyReceiver::class.java).apply {
            action = ACTION_PAIRING_REPLY
            putExtra(EXTRA_PAIRING_HOST, host)
            putExtra(EXTRA_PAIRING_PORT, port)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID,
            replyIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Ketik 6 digit kode pairing")
            .build()

        val replyAction = NotificationCompat.Action.Builder(
            0,
            "Masukkan Kode",
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_HEADSUP_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(replyAction)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_SOUND)
            .setOnlyAlertOnce(false)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        runCatching {
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    fun showPairingNotification(context: Context) = showWaitingNotification(context)

    fun updatePairingStatus(context: Context, title: String, message: String) {
        val appContext = context.applicationContext
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.cancel(NOTIFICATION_WAIT_ID)
        }
        ensureWaitChannel(appContext, nm)

        val notification = NotificationCompat.Builder(appContext, CHANNEL_WAIT_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

        runCatching {
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    fun dismiss(context: Context) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.cancel(NOTIFICATION_WAIT_ID)
            nm.cancel(NOTIFICATION_ID)
        }
    }

    private fun ensureWaitChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_WAIT_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_WAIT_ID,
            context.getString(R.string.pairing_wait_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.pairing_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun ensureHeadsUpChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_HEADSUP_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_HEADSUP_ID,
            context.getString(R.string.pairing_headsup_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.pairing_channel_description)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 110L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }
}
