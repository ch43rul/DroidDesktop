package com.droiddesktop.launcher.daemon

import com.droiddesktop.launcher.tiling.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonProtocolTest {

    @Test
    fun encodeDecodeTaskListRoundTripPreservesFreeformAndFullscreenModes() {
        val tasks = listOf(
            DaemonTaskInfo(
                taskId = 42,
                packageName = "com.android.chrome",
                bounds = PixelRect(100, 80, 900, 680),
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
            ),
            DaemonTaskInfo(
                taskId = 77,
                packageName = "com.example.fullscreen",
                bounds = PixelRect(0, 0, 1080, 2400),
                windowingMode = 1
            )
        )

        val encoded = DaemonProtocol.encodeTaskList(tasks)
        val decoded = DaemonProtocol.decodeTaskList(encoded)

        assertEquals(tasks, decoded)
        assertTrue(decoded[0].isFreeform)
        assertFalse(decoded[1].isFreeform)
    }

    @Test
    fun decodeTaskListHandlesEmptyAndMalformedEntriesSafely() {
        assertEquals(emptyList<DaemonTaskInfo>(), DaemonProtocol.decodeTaskList(""))
        assertEquals(emptyList<DaemonTaskInfo>(), DaemonProtocol.decodeTaskList("   "))

        val mixed = "bad_entry;12,com.valid.app,10,20,300,400,5;99,,0,0,10,10,1;notanint,pkg,1,2,3,4,5;15,com.short,1,2"
        val decoded = DaemonProtocol.decodeTaskList(mixed)

        assertEquals(1, decoded.size)
        assertEquals(12, decoded[0].taskId)
        assertEquals("com.valid.app", decoded[0].packageName)
        assertEquals(PixelRect(10, 20, 300, 400), decoded[0].bounds)
        assertTrue(decoded[0].isFreeform)
    }

    @Test
    fun encodeTaskListStripsDelimiterCharactersFromPackageName() {
        val raw = listOf(
            DaemonTaskInfo(
                taskId = 5,
                packageName = "com.weird,pkg;name",
                bounds = PixelRect(1, 2, 30, 40),
                windowingMode = 5
            )
        )

        val encoded = DaemonProtocol.encodeTaskList(raw)
        val decoded = DaemonProtocol.decodeTaskList(encoded)

        assertEquals(1, decoded.size)
        assertEquals("com.weirdpkgname", decoded[0].packageName)
        assertEquals(5, decoded[0].taskId)
        assertEquals(PixelRect(1, 2, 30, 40), decoded[0].bounds)
    }

    @Test
    fun developerModeStatusIsFreeformReadyLogic() {
        assertFalse(
            DeveloperModeStatus(
                developerOptionsEnabled = false,
                freeformSupportEnabled = true,
                forceResizableEnabled = true,
                nonResizableMultiWindowEnabled = true
            ).isFreeformReady
        )
        assertFalse(
            DeveloperModeStatus(
                developerOptionsEnabled = true,
                freeformSupportEnabled = false,
                forceResizableEnabled = false,
                nonResizableMultiWindowEnabled = true
            ).isFreeformReady
        )
        assertTrue(
            DeveloperModeStatus(
                developerOptionsEnabled = true,
                freeformSupportEnabled = true,
                forceResizableEnabled = false,
                nonResizableMultiWindowEnabled = false
            ).isFreeformReady
        )
        assertTrue(
            DeveloperModeStatus(
                developerOptionsEnabled = true,
                freeformSupportEnabled = false,
                forceResizableEnabled = true,
                nonResizableMultiWindowEnabled = false
            ).isFreeformReady
        )
    }

    @Test
    fun parsePairingReplyAcceptsDiscoveredPortAndManualPortOverride() {
        assertEquals(37845 to "123456", AdbPairingNotificationHelper.parsePairingReply("123456", 37845))
        assertEquals(37845 to "123456", AdbPairingNotificationHelper.parsePairingReply(" 123 456 ", 37845))
        assertEquals(37845 to "123456", AdbPairingNotificationHelper.parsePairingReply("123-456", 37845))
        assertEquals(41234 to "654321", AdbPairingNotificationHelper.parsePairingReply("41234:654321", 37845))
        assertEquals(41234 to "654321", AdbPairingNotificationHelper.parsePairingReply("41234:654321", null))
    }

    @Test
    fun parsePairingReplyUsesDiscoveredPortForPlainSixDigitCode() {
        assertEquals(41234 to "654321", AdbPairingNotificationHelper.parsePairingReply("654321", 41234))
    }

    @Test
    fun parsePairingReplyRejectsMissingPortAndInvalidValues() {
        assertNull(AdbPairingNotificationHelper.parsePairingReply("123456", null))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("12345", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("1234567", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("12345a", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("0:123456", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("65536:123456", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("abc:123456", 37845))
        assertNull(AdbPairingNotificationHelper.parsePairingReply("37845:123456:99", 37845))
    }

    @Test
    fun launchFreeformCommandFormatAndArgumentParsing() {
        assertEquals("LAUNCH_FREEFORM", DaemonProtocol.CMD_LAUNCH_FREEFORM)
        assertEquals(5, DaemonTaskInfo.WINDOWING_MODE_FREEFORM)

        val pkg = "com.android.chrome"
        val cls = "com.google.android.apps.chrome.Main"
        val commandLine = "${DaemonProtocol.CMD_LAUNCH_FREEFORM} $pkg $cls 100 80 900 680"
        val parts = commandLine.split(Regex("\\s+"))

        assertEquals(7, parts.size)
        assertEquals(DaemonProtocol.CMD_LAUNCH_FREEFORM, parts[0])
        assertEquals(pkg, parts[1])
        assertEquals(cls, parts[2])
        assertEquals(100, parts[3].toIntOrNull())
        assertEquals(80, parts[4].toIntOrNull())
        assertEquals(900, parts[5].toIntOrNull())
        assertEquals(680, parts[6].toIntOrNull())
    }

    @Test
    fun launchFreeformReplyAndTaskCodecParsing() {
        assertEquals("OK", DaemonProtocol.RESP_OK)
        assertEquals("ERR", DaemonProtocol.RESP_ERR)

        val okReply = DaemonProtocol.RESP_OK
        val badArgsReply = "${DaemonProtocol.RESP_ERR} BAD_ARGS"
        assertTrue(okReply.startsWith(DaemonProtocol.RESP_OK))
        assertFalse(badArgsReply.startsWith(DaemonProtocol.RESP_OK))
        assertTrue(badArgsReply.startsWith(DaemonProtocol.RESP_ERR))

        val launched = DaemonTaskInfo(
            taskId = 108,
            packageName = "com.android.chrome",
            bounds = PixelRect(100, 80, 900, 680),
            windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
        )
        val tasksReply = "${DaemonProtocol.RESP_OK} ${DaemonProtocol.encodeTaskList(listOf(launched))}"
        assertTrue(tasksReply.startsWith(DaemonProtocol.RESP_OK))
        val payload = tasksReply.removePrefix(DaemonProtocol.RESP_OK).trim()
        val decoded = DaemonProtocol.decodeTaskList(payload)

        assertEquals(listOf(launched), decoded)
        assertTrue(decoded.single().isFreeform)
    }

    @Test
    fun encodeDecodeTaskListPreservesFocusAndZOrderAndLegacySevenFields() {
        val tasks = listOf(
            DaemonTaskInfo(
                taskId = 201,
                packageName = "com.google.android.apps.docs",
                bounds = PixelRect(800, 60, 2240, 960),
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM,
                isFocused = true,
                zOrderIndex = 0
            ),
            DaemonTaskInfo(
                taskId = 202,
                packageName = "com.android.documentsui",
                bounds = PixelRect(20, 60, 1200, 960),
                windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM,
                isFocused = false,
                zOrderIndex = 1
            )
        )

        val encoded = DaemonProtocol.encodeTaskList(tasks)
        val decoded = DaemonProtocol.decodeTaskList(encoded)
        assertEquals(tasks, decoded)
        assertTrue(decoded[0].isFocused)
        assertEquals(0, decoded[0].zOrderIndex)
        assertFalse(decoded[1].isFocused)
        assertEquals(1, decoded[1].zOrderIndex)

        val legacyPayload = "301,com.legacy.app,10,20,500,600,5"
        val legacyDecoded = DaemonProtocol.decodeTaskList(legacyPayload).single()
        assertEquals(301, legacyDecoded.taskId)
        assertEquals("com.legacy.app", legacyDecoded.packageName)
        assertFalse(legacyDecoded.isFocused)
        assertEquals(0, legacyDecoded.zOrderIndex)
    }

    @Test
    fun encodeStripsCrLfAndDecodeTrimsAllNineFields() {
        val encoded = DaemonProtocol.encodeTaskList(
            listOf(
                DaemonTaskInfo(
                    taskId = 42,
                    packageName = "com.evil\r\nINJECTED\nLINE\rONLY",
                    bounds = PixelRect(10, 20, 800, 600),
                    windowingMode = DaemonTaskInfo.WINDOWING_MODE_FREEFORM,
                    isFocused = true,
                    zOrderIndex = 3
                )
            )
        )
        assertFalse(encoded.contains('\r'))
        assertFalse(encoded.contains('\n'))
        assertEquals("com.evilINJECTEDLINEONLY", DaemonProtocol.decodeTaskList(encoded).single().packageName)

        val padded = " 114 , com.ws.app , 10 , 20 , 500 , 600 , 5 , 1 , 3 "
        val decoded = DaemonProtocol.decodeTaskList(padded).single()
        assertEquals(114, decoded.taskId)
        assertEquals("com.ws.app", decoded.packageName)
        assertEquals(PixelRect(10, 20, 500, 600), decoded.bounds)
        assertEquals(5, decoded.windowingMode)
        assertTrue(decoded.isFocused)
        assertEquals(3, decoded.zOrderIndex)
    }

    @Test
    fun pointerIconCommand_allowsOnlyExpectedAndroidTypes() {
        assertEquals("SET_POINTER_ICON", DaemonProtocol.CMD_SET_POINTER_ICON)
        assertTrue(0 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertTrue(1000 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertTrue(1014 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertTrue(1015 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertTrue(1016 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertTrue(1017 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertFalse(9999 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
        assertFalse(-1 in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES)
    }

    @Test
    fun fastAnimationsAndNavBarCommands_haveStableWireTokens() {
        assertEquals("SET_FAST_ANIMATIONS", DaemonProtocol.CMD_SET_FAST_ANIMATIONS)
        assertEquals("SET_NAV_BAR_HIDDEN", DaemonProtocol.CMD_SET_NAV_BAR_HIDDEN)
    }

    @Test
    fun cleanExitAndSystemSettingsCommands_haveStableWireTokens() {
        assertEquals("PREPARE_CLEAN_EXIT", DaemonProtocol.CMD_PREPARE_CLEAN_EXIT)
        assertEquals("GET_SYS_SETTING", DaemonProtocol.CMD_GET_SYS_SETTING)
        assertEquals("SET_SYS_SETTING", DaemonProtocol.CMD_SET_SYS_SETTING)
        assertEquals("SET_RADIO", DaemonProtocol.CMD_SET_RADIO)
    }
}
