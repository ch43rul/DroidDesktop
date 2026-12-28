package com.droiddesktop.launcher.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors physical USB OTG / Bluetooth mice and touchpads via [InputManager.InputDeviceListener]
 * while ignoring virtual devices and built-in touchscreens.
 */
class OtgDeviceMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val inputManager = appContext.getSystemService(Context.INPUT_SERVICE) as? InputManager

    private val _isHardwareMouseConnected = MutableStateFlow(false)
    val isHardwareMouseConnected: StateFlow<Boolean> = _isHardwareMouseConnected.asStateFlow()

    private var isStarted: Boolean = false

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            refresh()
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            refresh()
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            refresh()
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        inputManager?.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
        refresh()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        inputManager?.unregisterInputDeviceListener(deviceListener)
    }

    fun refresh(): Boolean {
        val connected = detectHardwareMouseConnected()
        _isHardwareMouseConnected.value = connected
        return connected
    }

    private fun detectHardwareMouseConnected(): Boolean {
        val ids = inputManager?.inputDeviceIds ?: InputDevice.getDeviceIds()
        for (id in ids) {
            if (id < 0) continue
            val device = inputManager?.getInputDevice(id) ?: InputDevice.getDevice(id) ?: continue
            if (device.isVirtual || !device.isEnabled) continue

            val sources = device.sources
            val isMouse = (sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
            val isTouchpad = (sources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
            if (!isMouse && !isTouchpad) continue

            val isTouchscreen = (sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN
            if (isTouchscreen && !isMouse) continue

            return true
        }
        return false
    }
}
