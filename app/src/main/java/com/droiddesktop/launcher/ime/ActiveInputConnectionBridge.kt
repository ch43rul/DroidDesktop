package com.droiddesktop.launcher.ime

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import java.lang.ref.WeakReference

/**
 * Thread-safe bridge holding a [WeakReference] to the active [InputConnection]
 * provided by [DroidDesktopNullImeService] so the floating glass 100% keyboard
 * can commit text directly without raising the system soft keyboard.
 */
object ActiveInputConnectionBridge {

    private val lock = Any()
    private var connectionRef: WeakReference<InputConnection>? = null

    val hasActiveConnection: Boolean
        get() = currentConnection() != null

    fun attach(ic: InputConnection?) {
        synchronized(lock) {
            connectionRef?.clear()
            connectionRef = ic?.let { WeakReference(it) }
        }
    }

    fun detach() {
        synchronized(lock) {
            connectionRef?.clear()
            connectionRef = null
        }
    }

    fun commitText(text: String): Boolean {
        val ic = currentConnection() ?: return false
        return runCatching {
            ic.commitText(text, 1)
        }.getOrDefault(false)
    }

    fun deleteBackward(): Boolean {
        val ic = currentConnection() ?: return false
        return runCatching {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingTextInCodePoints(1, 0) || ic.deleteSurroundingText(1, 0)
            }
        }.getOrDefault(false)
    }

    fun deleteForward(): Boolean {
        val ic = currentConnection() ?: return false
        return runCatching {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingTextInCodePoints(0, 1) || ic.deleteSurroundingText(0, 1)
            }
        }.getOrDefault(false)
    }

    fun sendKeyEvent(event: KeyEvent): Boolean {
        val ic = currentConnection() ?: return false
        return runCatching {
            ic.sendKeyEvent(event)
        }.getOrDefault(false)
    }

    fun performEnter(): Boolean {
        val ic = currentConnection() ?: return false
        return runCatching {
            val now = SystemClock.uptimeMillis()
            val down = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
            val up = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
            down && up
        }.getOrDefault(false)
    }

    private fun currentConnection(): InputConnection? = synchronized(lock) {
        val ic = connectionRef?.get()
        if (ic == null) {
            connectionRef = null
        }
        ic
    }
}
