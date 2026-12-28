package com.droiddesktop.launcher.ime

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo

/**
 * Headless IME that 100% suppresses Android's system soft keyboard in desktop mode
 * while keeping the active [android.view.inputmethod.InputConnection] bound to
 * [ActiveInputConnectionBridge] for direct text commitment from [FloatingFullKeyboardOverlay].
 */
class DroidDesktopNullImeService : InputMethodService() {

    override fun onCreateInputView(): View? = null

    override fun onCreateCandidatesView(): View? = null

    override fun onEvaluateInputViewShown(): Boolean = false

    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean = false

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onComputeInsets(outInsets: Insets?) {
        super.onComputeInsets(outInsets)
        outInsets?.apply {
            contentTopInsets = 0
            visibleTopInsets = 0
            touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            touchableRegion.setEmpty()
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        ActiveInputConnectionBridge.attach(currentInputConnection)
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        ActiveInputConnectionBridge.attach(currentInputConnection)
    }

    override fun onFinishInput() {
        ActiveInputConnectionBridge.detach()
        super.onFinishInput()
    }

    override fun onUnbindInput() {
        ActiveInputConnectionBridge.detach()
        super.onUnbindInput()
    }

    override fun onDestroy() {
        ActiveInputConnectionBridge.detach()
        super.onDestroy()
    }
}
