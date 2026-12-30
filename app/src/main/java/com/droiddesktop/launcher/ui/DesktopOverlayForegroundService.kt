package com.droiddesktop.launcher.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.droiddesktop.launcher.DroidDesktopApp
import com.droiddesktop.launcher.R
import com.droiddesktop.launcher.core.DisplayInsetsReader

/**
 * Persistent foreground service keeping the 95% Liquid Glass taskbar, freeform window chrome
 * pool, built-in wireless ADB daemon bridge, OTG mouse monitor, tilt sensors, and live
 * orientation metrics active while the user works inside 3rd-party apps (e.g. Chrome).
 */
class DesktopOverlayForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            pushCurrentDisplayMetrics()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        startInForeground()

        displayManager = getSystemService(DisplayManager::class.java)?.also { dm ->
            runCatching { dm.registerDisplayListener(displayListener, mainHandler) }
        }

        val container = (application as? DroidDesktopApp)?.container ?: return
        container.daemonBridge.start()
        container.otgDeviceMonitor.start()
        container.sensorTiltTracker.start()
        container.attachOverlaysIfPermitted()
        pushCurrentDisplayMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as? DroidDesktopApp)?.container
        if (container != null) {
            container.daemonBridge.start()
            container.otgDeviceMonitor.start()
            container.attachOverlaysIfPermitted()
            container.refreshMemoryAndSensors()
            pushCurrentDisplayMetrics()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pushCurrentDisplayMetrics()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        displayManager?.let { dm ->
            runCatching { dm.unregisterDisplayListener(displayListener) }
        }
        displayManager = null
        val container = (application as? DroidDesktopApp)?.container
        if (container?.isNullImeActive() == true) {
            container.restorePreviousIme()
        }
        container?.restoreSystemOverridesOnExit()
        container?.sensorTiltTracker?.stop()
        super.onDestroy()
    }

    private fun pushCurrentDisplayMetrics() {
        val container = (application as? DroidDesktopApp)?.container ?: return
        val wm = getSystemService(WindowManager::class.java)
        val insets = DisplayInsetsReader.read(this, wm)
        val bounds = wm?.let { runCatching { it.currentWindowMetrics.bounds }.getOrNull() }
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            container.updateDisplayMetrics(this, bounds.width(), bounds.height(), insets)
        } else {
            val dm = resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                container.updateDisplayMetrics(this, dm.widthPixels, dm.heightPixels, insets)
            }
        }
    }

    private fun startInForeground() {
        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.fgs_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, DesktopActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.fgs_notification_title))
            .setContentText(getString(R.string.fgs_notification_text))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "droiddesktop_shell_channel"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, DesktopOverlayForegroundService::class.java)
            runCatching {
                context.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DesktopOverlayForegroundService::class.java)
            runCatching {
                context.stopService(intent)
            }
        }
    }
}
