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

        val discovered = bridge.discovery.pairingEndpoint.value
        val parsed = AdbPairingNotificationHelper.parsePairingReply(rawReply, discovered?.port)
        if (parsed == null) {
            val hint = if (discovered == null) {
                "Port mDNS belum terdeteksi. Balas dengan format PORT:KODE (contoh 37845:123456)."
            } else {
                "Format tidak valid. Ketik 6 digit kode pairing atau PORT:KODE."
            }
            AdbPairingNotificationHelper.updatePairingStatus(context, "Format kode salah", hint)
            return
        }

        val (port, code) = parsed
        val host = discovered?.host ?: DEFAULT_LOOPBACK_HOST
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
                    AdbPairingNotificationHelper.updatePairingStatus(
                        context,
                        "Pairing berhasil",
                        message
                    )
                } else {
                    AdbPairingNotificationHelper.updatePairingStatus(
                        context,
                        "Pairing gagal",
                        message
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
