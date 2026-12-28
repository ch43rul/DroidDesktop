package com.droiddesktop.launcher.daemon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.droiddesktop.launcher.DroidDesktopApp
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles inline [RemoteInput] replies from [AdbPairingNotificationHelper] and forwards
 * validated pairing credentials to [LocalShellDaemonBridge.pairWithCode].
 */
class AdbPairingReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AdbPairingNotificationHelper.ACTION_PAIRING_REPLY) return

        val remoteInput = RemoteInput.getResultsFromIntent(intent)
        val rawReply = remoteInput
            ?.getCharSequence(AdbPairingNotificationHelper.KEY_TEXT_REPLY)
            ?.toString()
            .orEmpty()

        val bridge = (context.applicationContext as? DroidDesktopApp)?.container?.daemonBridge
        if (bridge == null) {
            AdbPairingNotificationHelper.updatePairingStatus(
                context,
                "Pairing gagal",
                "Bridge daemon belum siap. Buka DroidDesktop lalu coba lagi."
            )
            return
        }

        val extraHost = intent.getStringExtra(AdbPairingNotificationHelper.EXTRA_PAIRING_HOST)
        val extraPort = intent.getIntExtra(AdbPairingNotificationHelper.EXTRA_PAIRING_PORT, -1)
            .takeIf { it in 1..65535 }
        val discovered = bridge.discovery.pairingEndpoint.value
        val fallbackPort = discovered?.port ?: extraPort
        val host = discovered?.host?.takeIf { it.isNotBlank() }
            ?: extraHost?.takeIf { it.isNotBlank() }
            ?: DEFAULT_LOOPBACK_HOST

        val parsed = AdbPairingNotificationHelper.parsePairingReply(rawReply, fallbackPort)
        if (parsed == null) {
            if (fallbackPort != null) {
                AdbPairingNotificationHelper.showPairingCodeHeadsUp(
                    context,
                    host,
                    fallbackPort,
                    errorPrefix = "Kode harus 6 digit (Port $fallbackPort)"
                )
            } else {
                AdbPairingNotificationHelper.updatePairingStatus(
                    context,
                    "Format kode salah",
                    "Port mDNS belum terdeteksi. Balas dengan format PORT:KODE (contoh 37845:123456)."
                )
            }
            return
        }

        val (port, code) = parsed
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)

        fun finishSafely() {
            if (finished.compareAndSet(false, true)) {
                runCatching { pendingResult.finish() }
            }
        }

        try {
            AdbPairingNotificationHelper.updatePairingStatus(
                context,
                "Memasangkan DroidDesktop...",
                "Menghubungkan ke $host:$port"
            )
            bridge.pairWithCode(
                host = host,
                port = port,
                pairingCode = code
            ) { ok, message ->
                if (ok) {
                    runCatching {
                        (context.applicationContext as? DroidDesktopApp)?.container?.onPairingSucceeded()
                    }
                    AdbPairingNotificationHelper.updatePairingStatus(
                        context,
                        "DroidDesktop Daemon Aktif!",
                        message
                    )
                } else {
                    AdbPairingNotificationHelper.showPairingCodeHeadsUp(
                        context,
                        host,
                        port,
                        errorPrefix = "Gagal ($message) — coba lagi"
                    )
                }
                finishSafely()
            }
        } catch (err: Throwable) {
            AdbPairingNotificationHelper.updatePairingStatus(
                context,
                "Pairing gagal",
                err.message ?: "Terjadi kesalahan saat memproses pairing."
            )
            finishSafely()
        }
    }

    private companion object {
        const val DEFAULT_LOOPBACK_HOST = "127.0.0.1"
    }
}
