package com.droiddesktop.launcher.ime

import android.view.KeyEvent

/**
 * Selectable floating keyboard size presets from the keyboard header bar.
 */
enum class KeyboardScale(
    val displayName: String,
    val heightFraction: Float,
    val widthFraction: Float
) {
    COMPACT("Simple", 0.28f, 0.78f),
    STANDARD("Standar", 0.35f, 0.90f),
    WIDE("Full", 0.42f, 0.99f)
}

/**
 * Semantic category used for styling, routing, and repeat behavior.
 */
enum class KeyCategory {
    ALPHA,
    FUNCTION,
    MULTIMEDIA,
    MODIFIER,
    NAVIGATION,
    NUMPAD,
    SYSTEM
}

/**
 * Declarative specification for a single keycap in the Full 100% ANSI + Multimedia keyboard.
 */
data class KeySpec(
    val id: String,
    val label: String,
    val shiftedLabel: String? = null,
    val keyCode: Int,
    val weight: Float = 1f,
    val category: KeyCategory,
    val commitText: String? = null,
    val shiftedText: String? = null,
    val numLockOffKeyCode: Int? = null,
    val isModifier: Boolean = false
)

/**
 * Pure-Kotlin modifier and lock toggle state shared by layout resolution and overlay dispatch.
 */
data class KeyboardModifierState(
    val shiftActive: Boolean = false,
    val capsLock: Boolean = false,
    val ctrlActive: Boolean = false,
    val altActive: Boolean = false,
    val metaActive: Boolean = false,
    val numLock: Boolean = true
) {
    val hasCommandModifier: Boolean
        get() = ctrlActive || altActive || metaActive

    fun metaStateMask(): Int {
        var mask = 0
        if (shiftActive) {
            mask = mask or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        }
        if (capsLock) {
            mask = mask or KeyEvent.META_CAPS_LOCK_ON
        }
        if (ctrlActive) {
            mask = mask or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        if (altActive) {
            mask = mask or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        }
        if (metaActive) {
            mask = mask or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        }
        if (numLock) {
            mask = mask or KeyEvent.META_NUM_LOCK_ON
        }
        return mask
    }

    fun resolveText(spec: KeySpec): String? {
        val base = spec.commitText ?: return null
        if (!numLock && spec.numLockOffKeyCode != null) {
            return null
        }
        if (spec.category == KeyCategory.ALPHA && base.length == 1 && base[0].isLetter()) {
            val useUpper = shiftActive xor capsLock
            return if (useUpper) {
                spec.shiftedText ?: base.uppercase()
            } else {
                base.lowercase()
            }
        }
        return if (shiftActive && spec.shiftedText != null) {
            spec.shiftedText
        } else {
            base
        }
    }

    fun resolveKeyCode(spec: KeySpec): Int {
        return if (!numLock && spec.numLockOffKeyCode != null) {
            spec.numLockOffKeyCode
        } else {
            spec.keyCode
        }
    }

    fun consumeOneShotModifiers(): KeyboardModifierState = copy(
        shiftActive = false,
        ctrlActive = false,
        altActive = false,
        metaActive = false
    )
}

/**
 * Pure-Kotlin definition of the complete 100% PC Desktop ANSI keyboard layout
 * augmented with 8 dedicated multimedia control keys in Row 0.
 */
object FullKeyboardLayoutModel {

    const val SIMPLE_BLOCK_UNITS = 12f
    const val MAIN_BLOCK_UNITS = 15f
    const val NAV_CLUSTER_UNITS = 3f
    const val NUMPAD_UNITS = 4f
    const val CLUSTER_GAP_UNITS = 0.35f
    const val STANDARD_TOTAL_UNITS =
        MAIN_BLOCK_UNITS + CLUSTER_GAP_UNITS + NAV_CLUSTER_UNITS
    const val TOTAL_KEYBOARD_UNITS =
        MAIN_BLOCK_UNITS + CLUSTER_GAP_UNITS + NAV_CLUSTER_UNITS + CLUSTER_GAP_UNITS + NUMPAD_UNITS

    private fun letterKey(ch: Char, keyCode: Int): KeySpec {
        val lower = ch.lowercaseChar().toString()
        val upper = ch.uppercaseChar().toString()
        return KeySpec(
            id = lower,
            label = upper,
            keyCode = keyCode,
            weight = 1f,
            category = KeyCategory.ALPHA,
            commitText = lower,
            shiftedText = upper
        )
    }

    private fun symbolKey(
        id: String,
        label: String,
        shiftedLabel: String,
        keyCode: Int,
        commitText: String = label,
        shiftedText: String = shiftedLabel,
        weight: Float = 1f
    ): KeySpec = KeySpec(
        id = id,
        label = label,
        shiftedLabel = shiftedLabel,
        keyCode = keyCode,
        weight = weight,
        category = KeyCategory.ALPHA,
        commitText = commitText,
        shiftedText = shiftedText
    )

    val functionAndMediaRow: List<KeySpec> = listOf(
        KeySpec("esc", "Esc", keyCode = KeyEvent.KEYCODE_ESCAPE, weight = 1.15f, category = KeyCategory.FUNCTION),
        KeySpec("f1", "F1", keyCode = KeyEvent.KEYCODE_F1, category = KeyCategory.FUNCTION),
        KeySpec("f2", "F2", keyCode = KeyEvent.KEYCODE_F2, category = KeyCategory.FUNCTION),
        KeySpec("f3", "F3", keyCode = KeyEvent.KEYCODE_F3, category = KeyCategory.FUNCTION),
        KeySpec("f4", "F4", keyCode = KeyEvent.KEYCODE_F4, category = KeyCategory.FUNCTION),
        KeySpec("f5", "F5", keyCode = KeyEvent.KEYCODE_F5, category = KeyCategory.FUNCTION),
        KeySpec("f6", "F6", keyCode = KeyEvent.KEYCODE_F6, category = KeyCategory.FUNCTION),
        KeySpec("f7", "F7", keyCode = KeyEvent.KEYCODE_F7, category = KeyCategory.FUNCTION),
        KeySpec("f8", "F8", keyCode = KeyEvent.KEYCODE_F8, category = KeyCategory.FUNCTION),
        KeySpec("f9", "F9", keyCode = KeyEvent.KEYCODE_F9, category = KeyCategory.FUNCTION),
        KeySpec("f10", "F10", keyCode = KeyEvent.KEYCODE_F10, category = KeyCategory.FUNCTION),
        KeySpec("f11", "F11", keyCode = KeyEvent.KEYCODE_F11, category = KeyCategory.FUNCTION),
        KeySpec("f12", "F12", keyCode = KeyEvent.KEYCODE_F12, category = KeyCategory.FUNCTION),
        KeySpec("prtsc", "PrtSc", keyCode = KeyEvent.KEYCODE_SYSRQ, weight = 1.05f, category = KeyCategory.SYSTEM),
        KeySpec("scrlk", "ScrLk", keyCode = KeyEvent.KEYCODE_SCROLL_LOCK, weight = 1.05f, category = KeyCategory.SYSTEM),
        KeySpec("pause", "Pause", keyCode = KeyEvent.KEYCODE_BREAK, weight = 1.05f, category = KeyCategory.SYSTEM),
        KeySpec("media_mute", "Mute", keyCode = KeyEvent.KEYCODE_VOLUME_MUTE, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_vol_down", "Vol-", keyCode = KeyEvent.KEYCODE_VOLUME_DOWN, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_vol_up", "Vol+", keyCode = KeyEvent.KEYCODE_VOLUME_UP, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_prev", "Prev", keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_play_pause", "Play/Pause", keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_next", "Next", keyCode = KeyEvent.KEYCODE_MEDIA_NEXT, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_bright_down", "Bright-", keyCode = KeyEvent.KEYCODE_BRIGHTNESS_DOWN, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_bright_up", "Bright+", keyCode = KeyEvent.KEYCODE_BRIGHTNESS_UP, category = KeyCategory.MULTIMEDIA)
    )

    val mainRows: List<List<KeySpec>> = listOf(
        // Row 1: Number row (15.0u)
        listOf(
            symbolKey("grave", "`", "~", KeyEvent.KEYCODE_GRAVE),
            symbolKey("1", "1", "!", KeyEvent.KEYCODE_1),
            symbolKey("2", "2", "@", KeyEvent.KEYCODE_2),
            symbolKey("3", "3", "#", KeyEvent.KEYCODE_3),
            symbolKey("4", "4", "$", KeyEvent.KEYCODE_4),
            symbolKey("5", "5", "%", KeyEvent.KEYCODE_5),
            symbolKey("6", "6", "^", KeyEvent.KEYCODE_6),
            symbolKey("7", "7", "&", KeyEvent.KEYCODE_7),
            symbolKey("8", "8", "*", KeyEvent.KEYCODE_8),
            symbolKey("9", "9", "(", KeyEvent.KEYCODE_9),
            symbolKey("0", "0", ")", KeyEvent.KEYCODE_0),
            symbolKey("minus", "-", "_", KeyEvent.KEYCODE_MINUS),
            symbolKey("equals", "=", "+", KeyEvent.KEYCODE_EQUALS),
            KeySpec("backspace", "Bksp", keyCode = KeyEvent.KEYCODE_DEL, weight = 2f, category = KeyCategory.SYSTEM)
        ),
        // Row 2: QWERTY row (15.0u)
        listOf(
            KeySpec("tab", "Tab", keyCode = KeyEvent.KEYCODE_TAB, weight = 1.5f, category = KeyCategory.SYSTEM),
            letterKey('Q', KeyEvent.KEYCODE_Q),
            letterKey('W', KeyEvent.KEYCODE_W),
            letterKey('E', KeyEvent.KEYCODE_E),
            letterKey('R', KeyEvent.KEYCODE_R),
            letterKey('T', KeyEvent.KEYCODE_T),
            letterKey('Y', KeyEvent.KEYCODE_Y),
            letterKey('U', KeyEvent.KEYCODE_U),
            letterKey('I', KeyEvent.KEYCODE_I),
            letterKey('O', KeyEvent.KEYCODE_O),
            letterKey('P', KeyEvent.KEYCODE_P),
            symbolKey("lbracket", "[", "{", KeyEvent.KEYCODE_LEFT_BRACKET),
            symbolKey("rbracket", "]", "}", KeyEvent.KEYCODE_RIGHT_BRACKET),
            symbolKey("backslash", "\\", "|", KeyEvent.KEYCODE_BACKSLASH, weight = 1.5f)
        ),
        // Row 3: Home row (15.0u)
        listOf(
            KeySpec("caps", "Caps", keyCode = KeyEvent.KEYCODE_CAPS_LOCK, weight = 1.75f, category = KeyCategory.MODIFIER, isModifier = true),
            letterKey('A', KeyEvent.KEYCODE_A),
            letterKey('S', KeyEvent.KEYCODE_S),
            letterKey('D', KeyEvent.KEYCODE_D),
            letterKey('F', KeyEvent.KEYCODE_F),
            letterKey('G', KeyEvent.KEYCODE_G),
            letterKey('H', KeyEvent.KEYCODE_H),
            letterKey('J', KeyEvent.KEYCODE_J),
            letterKey('K', KeyEvent.KEYCODE_K),
            letterKey('L', KeyEvent.KEYCODE_L),
            symbolKey("semicolon", ";", ":", KeyEvent.KEYCODE_SEMICOLON),
            symbolKey("apostrophe", "'", "\"", KeyEvent.KEYCODE_APOSTROPHE),
            KeySpec("enter", "Enter", keyCode = KeyEvent.KEYCODE_ENTER, weight = 2.25f, category = KeyCategory.SYSTEM)
        ),
        // Row 4: Shift row (15.0u)
        listOf(
            KeySpec("lshift", "LShift", keyCode = KeyEvent.KEYCODE_SHIFT_LEFT, weight = 2.25f, category = KeyCategory.MODIFIER, isModifier = true),
            letterKey('Z', KeyEvent.KEYCODE_Z),
            letterKey('X', KeyEvent.KEYCODE_X),
            letterKey('C', KeyEvent.KEYCODE_C),
            letterKey('V', KeyEvent.KEYCODE_V),
            letterKey('B', KeyEvent.KEYCODE_B),
            letterKey('N', KeyEvent.KEYCODE_N),
            letterKey('M', KeyEvent.KEYCODE_M),
            symbolKey("comma", ",", "<", KeyEvent.KEYCODE_COMMA),
            symbolKey("period", ".", ">", KeyEvent.KEYCODE_PERIOD),
            symbolKey("slash", "/", "?", KeyEvent.KEYCODE_SLASH),
            KeySpec("rshift", "RShift", keyCode = KeyEvent.KEYCODE_SHIFT_RIGHT, weight = 2.75f, category = KeyCategory.MODIFIER, isModifier = true)
        ),
        // Row 5: Control/Meta/Space row (15.0u)
        listOf(
            KeySpec("lctrl", "LCtrl", keyCode = KeyEvent.KEYCODE_CTRL_LEFT, weight = 1.5f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("lwin", "Win", keyCode = KeyEvent.KEYCODE_META_LEFT, weight = 1.25f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("lalt", "LAlt", keyCode = KeyEvent.KEYCODE_ALT_LEFT, weight = 1.25f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("space", "Space", keyCode = KeyEvent.KEYCODE_SPACE, weight = 7.0f, category = KeyCategory.ALPHA, commitText = " "),
            KeySpec("ralt", "RAlt", keyCode = KeyEvent.KEYCODE_ALT_RIGHT, weight = 1.25f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("menu", "Menu", keyCode = KeyEvent.KEYCODE_MENU, weight = 1.25f, category = KeyCategory.SYSTEM),
            KeySpec("rctrl", "RCtrl", keyCode = KeyEvent.KEYCODE_CTRL_RIGHT, weight = 1.5f, category = KeyCategory.MODIFIER, isModifier = true)
        )
    )

    val navClusterRows: List<List<KeySpec>> = listOf(
        listOf(
            KeySpec("ins", "Ins", keyCode = KeyEvent.KEYCODE_INSERT, category = KeyCategory.NAVIGATION),
            KeySpec("home", "Home", keyCode = KeyEvent.KEYCODE_MOVE_HOME, category = KeyCategory.NAVIGATION),
            KeySpec("pgup", "PgUp", keyCode = KeyEvent.KEYCODE_PAGE_UP, category = KeyCategory.NAVIGATION)
        ),
        listOf(
            KeySpec("del", "Del", keyCode = KeyEvent.KEYCODE_FORWARD_DEL, category = KeyCategory.NAVIGATION),
            KeySpec("end", "End", keyCode = KeyEvent.KEYCODE_MOVE_END, category = KeyCategory.NAVIGATION),
            KeySpec("pgdn", "PgDn", keyCode = KeyEvent.KEYCODE_PAGE_DOWN, category = KeyCategory.NAVIGATION)
        )
    )

    val arrowUp: KeySpec =
        KeySpec("arrow_up", "↑", keyCode = KeyEvent.KEYCODE_DPAD_UP, category = KeyCategory.NAVIGATION)

    val arrowRow: List<KeySpec> = listOf(
        KeySpec("arrow_left", "←", keyCode = KeyEvent.KEYCODE_DPAD_LEFT, category = KeyCategory.NAVIGATION),
        KeySpec("arrow_down", "↓", keyCode = KeyEvent.KEYCODE_DPAD_DOWN, category = KeyCategory.NAVIGATION),
        KeySpec("arrow_right", "→", keyCode = KeyEvent.KEYCODE_DPAD_RIGHT, category = KeyCategory.NAVIGATION)
    )

    val numpadRow1: List<KeySpec> = listOf(
        KeySpec("num_lock", "Num", keyCode = KeyEvent.KEYCODE_NUM_LOCK, category = KeyCategory.NUMPAD, isModifier = true),
        KeySpec("kp_divide", "/", keyCode = KeyEvent.KEYCODE_NUMPAD_DIVIDE, category = KeyCategory.NUMPAD, commitText = "/"),
        KeySpec("kp_multiply", "*", keyCode = KeyEvent.KEYCODE_NUMPAD_MULTIPLY, category = KeyCategory.NUMPAD, commitText = "*"),
        KeySpec("kp_minus", "-", keyCode = KeyEvent.KEYCODE_NUMPAD_SUBTRACT, category = KeyCategory.NUMPAD, commitText = "-")
    )

    val numpadRow2: List<KeySpec> = listOf(
        KeySpec("kp_7", "7", shiftedLabel = "Home", keyCode = KeyEvent.KEYCODE_NUMPAD_7, category = KeyCategory.NUMPAD, commitText = "7", numLockOffKeyCode = KeyEvent.KEYCODE_MOVE_HOME),
        KeySpec("kp_8", "8", shiftedLabel = "↑", keyCode = KeyEvent.KEYCODE_NUMPAD_8, category = KeyCategory.NUMPAD, commitText = "8", numLockOffKeyCode = KeyEvent.KEYCODE_DPAD_UP),
        KeySpec("kp_9", "9", shiftedLabel = "PgUp", keyCode = KeyEvent.KEYCODE_NUMPAD_9, category = KeyCategory.NUMPAD, commitText = "9", numLockOffKeyCode = KeyEvent.KEYCODE_PAGE_UP)
    )

    val numpadRow3: List<KeySpec> = listOf(
        KeySpec("kp_4", "4", shiftedLabel = "←", keyCode = KeyEvent.KEYCODE_NUMPAD_4, category = KeyCategory.NUMPAD, commitText = "4", numLockOffKeyCode = KeyEvent.KEYCODE_DPAD_LEFT),
        KeySpec("kp_5", "5", keyCode = KeyEvent.KEYCODE_NUMPAD_5, category = KeyCategory.NUMPAD, commitText = "5"),
        KeySpec("kp_6", "6", shiftedLabel = "→", keyCode = KeyEvent.KEYCODE_NUMPAD_6, category = KeyCategory.NUMPAD, commitText = "6", numLockOffKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT)
    )

    val numpadPlus: KeySpec =
        KeySpec("kp_plus", "+", keyCode = KeyEvent.KEYCODE_NUMPAD_ADD, category = KeyCategory.NUMPAD, commitText = "+")

    val numpadRow4: List<KeySpec> = listOf(
        KeySpec("kp_1", "1", shiftedLabel = "End", keyCode = KeyEvent.KEYCODE_NUMPAD_1, category = KeyCategory.NUMPAD, commitText = "1", numLockOffKeyCode = KeyEvent.KEYCODE_MOVE_END),
        KeySpec("kp_2", "2", shiftedLabel = "↓", keyCode = KeyEvent.KEYCODE_NUMPAD_2, category = KeyCategory.NUMPAD, commitText = "2", numLockOffKeyCode = KeyEvent.KEYCODE_DPAD_DOWN),
        KeySpec("kp_3", "3", shiftedLabel = "PgDn", keyCode = KeyEvent.KEYCODE_NUMPAD_3, category = KeyCategory.NUMPAD, commitText = "3", numLockOffKeyCode = KeyEvent.KEYCODE_PAGE_DOWN)
    )

    val numpadRow5: List<KeySpec> = listOf(
        KeySpec("kp_0", "0", shiftedLabel = "Ins", keyCode = KeyEvent.KEYCODE_NUMPAD_0, weight = 2f, category = KeyCategory.NUMPAD, commitText = "0", numLockOffKeyCode = KeyEvent.KEYCODE_INSERT),
        KeySpec("kp_dot", ".", shiftedLabel = "Del", keyCode = KeyEvent.KEYCODE_NUMPAD_DOT, weight = 1f, category = KeyCategory.NUMPAD, commitText = ".", numLockOffKeyCode = KeyEvent.KEYCODE_FORWARD_DEL)
    )

    val numpadEnter: KeySpec =
        KeySpec("kp_enter", "Enter", keyCode = KeyEvent.KEYCODE_NUMPAD_ENTER, category = KeyCategory.NUMPAD)

    val numpadKeys: List<KeySpec> =
        numpadRow1 + numpadRow2 + numpadRow3 + numpadPlus + numpadRow4 + numpadRow5 + numpadEnter

    val standardTopRow: List<KeySpec> = listOf(
        KeySpec("esc", "Esc", keyCode = KeyEvent.KEYCODE_ESCAPE, weight = 1.25f, category = KeyCategory.FUNCTION),
        KeySpec("f1", "F1", keyCode = KeyEvent.KEYCODE_F1, category = KeyCategory.FUNCTION),
        KeySpec("f2", "F2", keyCode = KeyEvent.KEYCODE_F2, category = KeyCategory.FUNCTION),
        KeySpec("f3", "F3", keyCode = KeyEvent.KEYCODE_F3, category = KeyCategory.FUNCTION),
        KeySpec("f4", "F4", keyCode = KeyEvent.KEYCODE_F4, category = KeyCategory.FUNCTION),
        KeySpec("f5", "F5", keyCode = KeyEvent.KEYCODE_F5, category = KeyCategory.FUNCTION),
        KeySpec("f6", "F6", keyCode = KeyEvent.KEYCODE_F6, category = KeyCategory.FUNCTION),
        KeySpec("f7", "F7", keyCode = KeyEvent.KEYCODE_F7, category = KeyCategory.FUNCTION),
        KeySpec("f8", "F8", keyCode = KeyEvent.KEYCODE_F8, category = KeyCategory.FUNCTION),
        KeySpec("f9", "F9", keyCode = KeyEvent.KEYCODE_F9, category = KeyCategory.FUNCTION),
        KeySpec("f10", "F10", keyCode = KeyEvent.KEYCODE_F10, category = KeyCategory.FUNCTION),
        KeySpec("f11", "F11", keyCode = KeyEvent.KEYCODE_F11, category = KeyCategory.FUNCTION),
        KeySpec("f12", "F12", keyCode = KeyEvent.KEYCODE_F12, category = KeyCategory.FUNCTION),
        KeySpec("media_mute", "Mute", keyCode = KeyEvent.KEYCODE_VOLUME_MUTE, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_vol_down", "Vol-", keyCode = KeyEvent.KEYCODE_VOLUME_DOWN, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_vol_up", "Vol+", keyCode = KeyEvent.KEYCODE_VOLUME_UP, category = KeyCategory.MULTIMEDIA),
        KeySpec("media_play_pause", "Play/Pause", keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, category = KeyCategory.MULTIMEDIA)
    )

    val simpleRows: List<List<KeySpec>> = listOf(
        // Row 0: Digits + Backspace (12.0u)
        listOf(
            symbolKey("1", "1", "!", KeyEvent.KEYCODE_1),
            symbolKey("2", "2", "@", KeyEvent.KEYCODE_2),
            symbolKey("3", "3", "#", KeyEvent.KEYCODE_3),
            symbolKey("4", "4", "$", KeyEvent.KEYCODE_4),
            symbolKey("5", "5", "%", KeyEvent.KEYCODE_5),
            symbolKey("6", "6", "^", KeyEvent.KEYCODE_6),
            symbolKey("7", "7", "&", KeyEvent.KEYCODE_7),
            symbolKey("8", "8", "*", KeyEvent.KEYCODE_8),
            symbolKey("9", "9", "(", KeyEvent.KEYCODE_9),
            symbolKey("0", "0", ")", KeyEvent.KEYCODE_0),
            KeySpec("backspace", "Bksp", keyCode = KeyEvent.KEYCODE_DEL, weight = 2f, category = KeyCategory.SYSTEM)
        ),
        // Row 1: Tab + QWERTY + Delete (12.0u)
        listOf(
            KeySpec("tab", "Tab", keyCode = KeyEvent.KEYCODE_TAB, weight = 1f, category = KeyCategory.SYSTEM),
            letterKey('Q', KeyEvent.KEYCODE_Q),
            letterKey('W', KeyEvent.KEYCODE_W),
            letterKey('E', KeyEvent.KEYCODE_E),
            letterKey('R', KeyEvent.KEYCODE_R),
            letterKey('T', KeyEvent.KEYCODE_T),
            letterKey('Y', KeyEvent.KEYCODE_Y),
            letterKey('U', KeyEvent.KEYCODE_U),
            letterKey('I', KeyEvent.KEYCODE_I),
            letterKey('O', KeyEvent.KEYCODE_O),
            letterKey('P', KeyEvent.KEYCODE_P),
            KeySpec("del", "Del", keyCode = KeyEvent.KEYCODE_FORWARD_DEL, weight = 1f, category = KeyCategory.NAVIGATION)
        ),
        // Row 2: Caps + ASDFGHJKL + Enter (12.0u)
        listOf(
            KeySpec("caps", "Caps", keyCode = KeyEvent.KEYCODE_CAPS_LOCK, weight = 1.5f, category = KeyCategory.MODIFIER, isModifier = true),
            letterKey('A', KeyEvent.KEYCODE_A),
            letterKey('S', KeyEvent.KEYCODE_S),
            letterKey('D', KeyEvent.KEYCODE_D),
            letterKey('F', KeyEvent.KEYCODE_F),
            letterKey('G', KeyEvent.KEYCODE_G),
            letterKey('H', KeyEvent.KEYCODE_H),
            letterKey('J', KeyEvent.KEYCODE_J),
            letterKey('K', KeyEvent.KEYCODE_K),
            letterKey('L', KeyEvent.KEYCODE_L),
            KeySpec("enter", "Enter", keyCode = KeyEvent.KEYCODE_ENTER, weight = 1.5f, category = KeyCategory.SYSTEM)
        ),
        // Row 3: Shift + ZXCVBNM + Punctuation + Up arrow (12.0u)
        listOf(
            KeySpec("lshift", "LShift", keyCode = KeyEvent.KEYCODE_SHIFT_LEFT, weight = 1.5f, category = KeyCategory.MODIFIER, isModifier = true),
            letterKey('Z', KeyEvent.KEYCODE_Z),
            letterKey('X', KeyEvent.KEYCODE_X),
            letterKey('C', KeyEvent.KEYCODE_C),
            letterKey('V', KeyEvent.KEYCODE_V),
            letterKey('B', KeyEvent.KEYCODE_B),
            letterKey('N', KeyEvent.KEYCODE_N),
            letterKey('M', KeyEvent.KEYCODE_M),
            symbolKey("comma", ",", "<", KeyEvent.KEYCODE_COMMA, weight = 0.85f),
            symbolKey("period", ".", ">", KeyEvent.KEYCODE_PERIOD, weight = 0.85f),
            symbolKey("slash", "/", "?", KeyEvent.KEYCODE_SLASH, weight = 0.8f),
            arrowUp
        ),
        // Row 4: Modifiers + Space + Left/Down/Right arrows (12.0u)
        listOf(
            KeySpec("lctrl", "LCtrl", keyCode = KeyEvent.KEYCODE_CTRL_LEFT, weight = 1.25f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("lwin", "Win", keyCode = KeyEvent.KEYCODE_META_LEFT, weight = 1f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("lalt", "LAlt", keyCode = KeyEvent.KEYCODE_ALT_LEFT, weight = 1f, category = KeyCategory.MODIFIER, isModifier = true),
            KeySpec("space", "Space", keyCode = KeyEvent.KEYCODE_SPACE, weight = 5.75f, category = KeyCategory.ALPHA, commitText = " ")
        ) + arrowRow
    )

    fun keysForScale(scale: KeyboardScale): List<KeySpec> = when (scale) {
        KeyboardScale.COMPACT -> simpleRows.flatten()
        KeyboardScale.STANDARD ->
            standardTopRow +
                mainRows.flatten() +
                navClusterRows.flatten() +
                arrowUp +
                arrowRow
        KeyboardScale.WIDE -> allKeys()
    }

    fun allKeys(): List<KeySpec> =
        functionAndMediaRow +
            mainRows.flatten() +
            navClusterRows.flatten() +
            arrowUp +
            arrowRow +
            numpadKeys

    fun isRepeatable(spec: KeySpec): Boolean {
        if (spec.isModifier) return false
        if (spec.commitText != null) return true
        return spec.keyCode == KeyEvent.KEYCODE_DEL ||
            spec.keyCode == KeyEvent.KEYCODE_FORWARD_DEL ||
            spec.keyCode == KeyEvent.KEYCODE_TAB ||
            spec.keyCode == KeyEvent.KEYCODE_ENTER ||
            spec.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            spec.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            spec.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            spec.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            spec.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
            spec.keyCode == KeyEvent.KEYCODE_PAGE_UP ||
            spec.keyCode == KeyEvent.KEYCODE_PAGE_DOWN ||
            spec.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            spec.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            spec.keyCode == KeyEvent.KEYCODE_BRIGHTNESS_DOWN ||
            spec.keyCode == KeyEvent.KEYCODE_BRIGHTNESS_UP
    }
}
