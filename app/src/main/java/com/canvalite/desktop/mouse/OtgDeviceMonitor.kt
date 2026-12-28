package com.canvalite.desktop.mouse

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice

data class OtgDeviceStatus(
    val hasMouse: Boolean = false,
    val hasKeyboard: Boolean = false,
    val mouseNames: List<String> = emptyList(),
    val keyboardNames: List<String> = emptyList()
) {
    val hasAnyOtgInput: Boolean get() = hasMouse || hasKeyboard
}

/**
 * Monitors physical USB OTG / Bluetooth mouse (SOURCE_MOUSE) and hardware keyboard
 * (KEYBOARD_TYPE_ALPHABETIC) connections via InputManager without disturbing activity lifecycle.
 */
class OtgDeviceMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val inputManager = appContext.getSystemService(Context.INPUT_SERVICE) as? InputManager

    var currentStatus: OtgDeviceStatus = OtgDeviceStatus()
        private set

    var onStatusChanged: ((OtgDeviceStatus) -> Unit)? = null

    private var isStarted: Boolean = false

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            refresh(notifyIfChanged = true)
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            refresh(notifyIfChanged = true)
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            refresh(notifyIfChanged = true)
        }
    }

    fun start(notifyImmediately: Boolean = true) {
        if (isStarted) return
        isStarted = true
        inputManager?.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
        val initial = scanConnectedDevices()
        val changed = initial != currentStatus
        currentStatus = initial
        if (notifyImmediately && changed) {
            onStatusChanged?.invoke(initial)
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        inputManager?.unregisterInputDeviceListener(deviceListener)
    }

    fun refresh(notifyIfChanged: Boolean = true): OtgDeviceStatus {
        val next = scanConnectedDevices()
        val changed = next != currentStatus
        currentStatus = next
        if (notifyIfChanged && changed) {
            onStatusChanged?.invoke(next)
        }
        return next
    }

    fun scanConnectedDevices(): OtgDeviceStatus {
        val ids = inputManager?.inputDeviceIds ?: InputDevice.getDeviceIds()
        val mice = mutableListOf<String>()
        val keyboards = mutableListOf<String>()

        for (id in ids) {
            if (id < 0) continue
            val device = InputDevice.getDevice(id) ?: continue
            if (device.isVirtual) continue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && !device.isEnabled) continue

            val sources = device.sources
            val isMouse = (sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
            val isHardwareKeyboard =
                (sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                    device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

            val label = device.name?.takeIf { it.isNotBlank() } ?: "Device #$id"
            if (isMouse) {
                mice.add(label)
            }
            if (isHardwareKeyboard) {
                keyboards.add(label)
            }
        }

        return OtgDeviceStatus(
            hasMouse = mice.isNotEmpty(),
            hasKeyboard = keyboards.isNotEmpty(),
            mouseNames = mice,
            keyboardNames = keyboards
        )
    }
}
