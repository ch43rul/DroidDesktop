package com.droiddesktop.launcher.ime

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullKeyboardLayoutTest {

    private val allKeys: List<KeySpec> = FullKeyboardLayoutModel.allKeys()
    private val keyCodes: Set<Int> = allKeys.map { it.keyCode }.toSet()
    private val keysById: Map<String, KeySpec> = allKeys.associateBy { it.id }

    @Test
    fun allKeyIdsAreUnique() {
        val ids = allKeys.map { it.id }
        assertEquals("Duplicate key IDs detected in FullKeyboardLayoutModel", ids.size, ids.toSet().size)
    }

    @Test
    fun containsEscapeAndF1ThroughF12() {
        assertTrue(keyCodes.contains(KeyEvent.KEYCODE_ESCAPE))
        val expectedFunctions = listOf(
            KeyEvent.KEYCODE_F1,
            KeyEvent.KEYCODE_F2,
            KeyEvent.KEYCODE_F3,
            KeyEvent.KEYCODE_F4,
            KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_F6,
            KeyEvent.KEYCODE_F7,
            KeyEvent.KEYCODE_F8,
            KeyEvent.KEYCODE_F9,
            KeyEvent.KEYCODE_F10,
            KeyEvent.KEYCODE_F11,
            KeyEvent.KEYCODE_F12
        )
        expectedFunctions.forEach { code ->
            assertTrue("Missing function key code $code", keyCodes.contains(code))
        }
    }

    @Test
    fun containsAllEightMultimediaKeys() {
        val expectedMedia = listOf(
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
            KeyEvent.KEYCODE_BRIGHTNESS_UP
        )
        val mediaKeys = allKeys.filter { it.category == KeyCategory.MULTIMEDIA }
        assertEquals(8, mediaKeys.size)
        expectedMedia.forEach { code ->
            assertTrue("Missing multimedia key code $code", mediaKeys.any { it.keyCode == code })
        }
    }

    @Test
    fun containsSystemStripKeys() {
        assertTrue(keyCodes.contains(KeyEvent.KEYCODE_SYSRQ))
        assertTrue(keyCodes.contains(KeyEvent.KEYCODE_SCROLL_LOCK))
        assertTrue(keyCodes.contains(KeyEvent.KEYCODE_BREAK))
    }

    @Test
    fun containsFullAnsiMainBlockAndBalancedRowWeights() {
        assertEquals(5, FullKeyboardLayoutModel.mainRows.size)
        FullKeyboardLayoutModel.mainRows.forEachIndexed { index, row ->
            val sum = row.sumOf { it.weight.toDouble() }.toFloat()
            assertEquals("Main row $index should sum to 15.0u", 15f, sum, 0.001f)
        }

        // Letters A-Z
        for (ch in 'a'..'z') {
            assertNotNull("Missing letter $ch", keysById[ch.toString()])
        }
        // Number row digits and core symbols
        for (d in '0'..'9') {
            assertNotNull("Missing digit $d", keysById[d.toString()])
        }
        listOf(
            "grave", "minus", "equals", "backspace",
            "tab", "lbracket", "rbracket", "backslash",
            "caps", "semicolon", "apostrophe", "enter",
            "lshift", "comma", "period", "slash", "rshift",
            "lctrl", "lwin", "lalt", "space", "ralt", "menu", "rctrl"
        ).forEach { id ->
            assertNotNull("Missing main block key '$id'", keysById[id])
        }
    }

    @Test
    fun containsNavigationClusterAndFourArrowKeys() {
        val expectedNav = listOf(
            KeyEvent.KEYCODE_INSERT,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_RIGHT
        )
        expectedNav.forEach { code ->
            assertTrue("Missing navigation key code $code", keyCodes.contains(code))
        }
    }

    @Test
    fun containsFullNumpad() {
        val expectedNumpad = listOf(
            KeyEvent.KEYCODE_NUM_LOCK,
            KeyEvent.KEYCODE_NUMPAD_DIVIDE,
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY,
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
            KeyEvent.KEYCODE_NUMPAD_ADD,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_NUMPAD_0,
            KeyEvent.KEYCODE_NUMPAD_1,
            KeyEvent.KEYCODE_NUMPAD_2,
            KeyEvent.KEYCODE_NUMPAD_3,
            KeyEvent.KEYCODE_NUMPAD_4,
            KeyEvent.KEYCODE_NUMPAD_5,
            KeyEvent.KEYCODE_NUMPAD_6,
            KeyEvent.KEYCODE_NUMPAD_7,
            KeyEvent.KEYCODE_NUMPAD_8,
            KeyEvent.KEYCODE_NUMPAD_9,
            KeyEvent.KEYCODE_NUMPAD_DOT
        )
        expectedNumpad.forEach { code ->
            assertTrue("Missing numpad key code $code", keyCodes.contains(code))
        }
    }

    @Test
    fun shiftAndCapsLockResolveLettersAndSymbolsProperly() {
        val letterA = keysById.getValue("a")
        val digit1 = keysById.getValue("1")
        val semicolon = keysById.getValue("semicolon")

        val normal = KeyboardModifierState()
        assertEquals("a", normal.resolveText(letterA))
        assertEquals("1", normal.resolveText(digit1))
        assertEquals(";", normal.resolveText(semicolon))

        val shiftOnly = KeyboardModifierState(shiftActive = true)
        assertEquals("A", shiftOnly.resolveText(letterA))
        assertEquals("!", shiftOnly.resolveText(digit1))
        assertEquals(":", shiftOnly.resolveText(semicolon))

        val capsOnly = KeyboardModifierState(capsLock = true)
        assertEquals("A", capsOnly.resolveText(letterA))
        assertEquals("1", capsOnly.resolveText(digit1))
        assertEquals(";", capsOnly.resolveText(semicolon))

        val shiftAndCaps = KeyboardModifierState(shiftActive = true, capsLock = true)
        assertEquals("a", shiftAndCaps.resolveText(letterA))
        assertEquals("!", shiftAndCaps.resolveText(digit1))
        assertEquals(":", shiftAndCaps.resolveText(semicolon))
    }

    @Test
    fun metaStateMaskReflectsAllModifiersAndLocks() {
        val none = KeyboardModifierState(numLock = false)
        assertEquals(0, none.metaStateMask())

        val all = KeyboardModifierState(
            shiftActive = true,
            capsLock = true,
            ctrlActive = true,
            altActive = true,
            metaActive = true,
            numLock = true
        )
        val mask = all.metaStateMask()
        assertTrue(mask and KeyEvent.META_SHIFT_ON != 0)
        assertTrue(mask and KeyEvent.META_SHIFT_LEFT_ON != 0)
        assertTrue(mask and KeyEvent.META_CAPS_LOCK_ON != 0)
        assertTrue(mask and KeyEvent.META_CTRL_ON != 0)
        assertTrue(mask and KeyEvent.META_CTRL_LEFT_ON != 0)
        assertTrue(mask and KeyEvent.META_ALT_ON != 0)
        assertTrue(mask and KeyEvent.META_ALT_LEFT_ON != 0)
        assertTrue(mask and KeyEvent.META_META_ON != 0)
        assertTrue(mask and KeyEvent.META_META_LEFT_ON != 0)
        assertTrue(mask and KeyEvent.META_NUM_LOCK_ON != 0)
    }

    @Test
    fun consumeOneShotModifiersClearsTransientAndPreservesLocks() {
        val state = KeyboardModifierState(
            shiftActive = true,
            capsLock = true,
            ctrlActive = true,
            altActive = true,
            metaActive = true,
            numLock = false
        )
        val consumed = state.consumeOneShotModifiers()
        assertFalse(consumed.shiftActive)
        assertFalse(consumed.ctrlActive)
        assertFalse(consumed.altActive)
        assertFalse(consumed.metaActive)
        assertTrue(consumed.capsLock)
        assertFalse(consumed.numLock)
    }

    @Test
    fun numLockToggleSwitchesNumpadKeyCodesAndText() {
        val expectedMappings = mapOf(
            "kp_8" to (KeyEvent.KEYCODE_NUMPAD_8 to KeyEvent.KEYCODE_DPAD_UP),
            "kp_2" to (KeyEvent.KEYCODE_NUMPAD_2 to KeyEvent.KEYCODE_DPAD_DOWN),
            "kp_4" to (KeyEvent.KEYCODE_NUMPAD_4 to KeyEvent.KEYCODE_DPAD_LEFT),
            "kp_6" to (KeyEvent.KEYCODE_NUMPAD_6 to KeyEvent.KEYCODE_DPAD_RIGHT),
            "kp_7" to (KeyEvent.KEYCODE_NUMPAD_7 to KeyEvent.KEYCODE_MOVE_HOME),
            "kp_1" to (KeyEvent.KEYCODE_NUMPAD_1 to KeyEvent.KEYCODE_MOVE_END),
            "kp_9" to (KeyEvent.KEYCODE_NUMPAD_9 to KeyEvent.KEYCODE_PAGE_UP),
            "kp_3" to (KeyEvent.KEYCODE_NUMPAD_3 to KeyEvent.KEYCODE_PAGE_DOWN),
            "kp_0" to (KeyEvent.KEYCODE_NUMPAD_0 to KeyEvent.KEYCODE_INSERT),
            "kp_dot" to (KeyEvent.KEYCODE_NUMPAD_DOT to KeyEvent.KEYCODE_FORWARD_DEL)
        )

        val numOn = KeyboardModifierState(numLock = true)
        val numOff = KeyboardModifierState(numLock = false)

        expectedMappings.forEach { (id, codes) ->
            val spec = keysById.getValue(id)
            assertEquals("NumLock ON keyCode mismatch for $id", codes.first, numOn.resolveKeyCode(spec))
            assertEquals("NumLock OFF keyCode mismatch for $id", codes.second, numOff.resolveKeyCode(spec))
            assertNotNull("NumLock ON should resolve text for $id", numOn.resolveText(spec))
            assertNull("NumLock OFF should emit nav keyCode, not text, for $id", numOff.resolveText(spec))
        }
    }

    @Test
    fun keyboardScalePresetsExposeIncreasingDimensions() {
        assertTrue(KeyboardScale.COMPACT.widthFraction < KeyboardScale.STANDARD.widthFraction)
        assertTrue(KeyboardScale.STANDARD.widthFraction < KeyboardScale.WIDE.widthFraction)
        assertTrue(KeyboardScale.COMPACT.heightFraction < KeyboardScale.STANDARD.heightFraction)
        assertTrue(KeyboardScale.STANDARD.heightFraction < KeyboardScale.WIDE.heightFraction)
    }

    @Test
    fun simpleKeyboardRowsAreBalancedAndEssential() {
        val rows = FullKeyboardLayoutModel.simpleRows
        assertEquals(5, rows.size)
        rows.forEachIndexed { index, row ->
            val sum = row.sumOf { it.weight.toDouble() }.toFloat()
            assertEquals("Simple row $index should sum to 12.0u", 12.0f, sum, 0.001f)
        }

        val simpleKeys = rows.flatten()
        val ids = simpleKeys.map { it.id }
        assertEquals("Duplicate key IDs detected in simpleRows", ids.size, ids.toSet().size)

        val simpleById = simpleKeys.associateBy { it.id }
        for (ch in 'a'..'z') {
            assertNotNull("Missing letter $ch in Simple layout", simpleById[ch.toString()])
        }
        for (d in '0'..'9') {
            assertNotNull("Missing digit $d in Simple layout", simpleById[d.toString()])
        }
        listOf(
            "arrow_up", "arrow_left", "arrow_down", "arrow_right",
            "space", "enter", "backspace"
        ).forEach { id ->
            assertNotNull("Missing essential key '$id' in Simple layout", simpleById[id])
        }
    }

    @Test
    fun threeKeyboardModelsIncreaseKeyCountFromSimpleToStandarToFull() {
        assertEquals("Simple", KeyboardScale.COMPACT.displayName)
        assertEquals("Standar", KeyboardScale.STANDARD.displayName)
        assertEquals("Full", KeyboardScale.WIDE.displayName)

        val simpleKeys = FullKeyboardLayoutModel.keysForScale(KeyboardScale.COMPACT)
        val standarKeys = FullKeyboardLayoutModel.keysForScale(KeyboardScale.STANDARD)
        val fullKeys = FullKeyboardLayoutModel.keysForScale(KeyboardScale.WIDE)

        assertTrue(simpleKeys.size < standarKeys.size)
        assertTrue(standarKeys.size < fullKeys.size)
        assertTrue(standarKeys.none { it.category == KeyCategory.NUMPAD })
        assertTrue(fullKeys.any { it.category == KeyCategory.NUMPAD })
    }
}
