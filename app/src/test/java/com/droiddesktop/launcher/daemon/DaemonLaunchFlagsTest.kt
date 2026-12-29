package com.droiddesktop.launcher.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonLaunchFlagsTest {

    @Test
    fun launchRestoreAndHomeFlagsAlwaysIncludeNoAnimationBit() {
        val noAnim = DaemonLaunchFlags.FLAG_ACTIVITY_NO_ANIMATION
        assertEquals(0x00010000, noAnim)

        val launchFlags = DaemonLaunchFlags.buildLaunchFlags(isRestore = false)
        assertEquals(0x18010000, launchFlags)
        assertTrue((launchFlags and noAnim) != 0)
        assertEquals("0x18010000", DaemonLaunchFlags.toHexString(launchFlags))

        val restoreFlags = DaemonLaunchFlags.buildLaunchFlags(isRestore = true)
        assertEquals(0x10030000, restoreFlags)
        assertTrue((restoreFlags and noAnim) != 0)
        assertEquals("0x10030000", DaemonLaunchFlags.toHexString(restoreFlags))

        val homeFlags = DaemonLaunchFlags.HOME_MINIMIZE_FLAGS
        assertEquals(0x10010000, homeFlags)
        assertTrue((homeFlags and noAnim) != 0)
        assertEquals("0x10010000", DaemonLaunchFlags.toHexString(homeFlags))
    }

    @Test
    fun isStartSuccess_matchesAospSuccessRangeZeroToNinetyNine() {
        assertTrue(DaemonLaunchFlags.isStartSuccess(0)) // START_SUCCESS
        assertTrue(DaemonLaunchFlags.isStartSuccess(2)) // START_TASK_TO_FRONT
        assertTrue(DaemonLaunchFlags.isStartSuccess(3)) // START_DELIVERED_TO_TOP
        assertTrue(DaemonLaunchFlags.isStartSuccess(99)) // LAST_START_SUCCESS_CODE

        assertFalse(DaemonLaunchFlags.isStartSuccess(100)) // START_SWITCHES_CANCELED
        assertFalse(DaemonLaunchFlags.isStartSuccess(101)) // START_RETURN_LOCK_TASK_MODE_VIOLATION
        assertFalse(DaemonLaunchFlags.isStartSuccess(102)) // START_ABORTED
        assertFalse(DaemonLaunchFlags.isStartSuccess(199)) // LAST_START_NON_FATAL_ERROR_CODE
        assertFalse(DaemonLaunchFlags.isStartSuccess(-1))
        assertFalse(DaemonLaunchFlags.isStartSuccess(-91)) // START_PERMISSION_DENIED
        assertFalse(DaemonLaunchFlags.isStartSuccess(-96)) // START_ABORTED (legacy negative)
    }

    private interface FakeAppThread
    private class FakeIntent
    private interface FakeBinder
    private class FakeProfilerInfo
    private class FakeBundle

    private interface MockActivityManagerFull {
        fun startActivityAsUserWithFeature(
            caller: FakeAppThread?,
            callingPackage: String?,
            callingFeatureId: String?,
            intent: FakeIntent?,
            resolvedType: String?,
            resultTo: FakeBinder?,
            resultWho: String?,
            requestCode: Int,
            startFlags: Int,
            profilerInfo: FakeProfilerInfo?,
            options: FakeBundle?,
            userId: Int
        ): Int
    }

    private interface MockActivityTaskManagerAsUser {
        fun startActivityAsUser(
            caller: FakeAppThread?,
            callingPackage: String?,
            callingFeatureId: String?,
            intent: FakeIntent?,
            resolvedType: String?,
            resultTo: FakeBinder?,
            resultWho: String?,
            requestCode: Int,
            startFlags: Int,
            profilerInfo: FakeProfilerInfo?,
            options: FakeBundle?,
            userId: Int
        ): Int
    }

    private interface MockActivityTaskManagerNoUser {
        fun startActivity(
            caller: FakeAppThread?,
            callingPackage: String?,
            callingFeatureId: String?,
            intent: FakeIntent?,
            resolvedType: String?,
            resultTo: FakeBinder?,
            resultWho: String?,
            requestCode: Int,
            startFlags: Int,
            profilerInfo: FakeProfilerInfo?,
            options: FakeBundle?
        ): Int
    }

    private interface MockActivityManagerLegacy {
        fun startActivity(
            caller: FakeAppThread?,
            callingPackage: String?,
            intent: FakeIntent?,
            resolvedType: String?,
            resultTo: FakeBinder?,
            resultWho: String?,
            requestCode: Int,
            startFlags: Int,
            profilerInfo: FakeProfilerInfo?,
            options: FakeBundle?
        ): Int
    }

    private interface MockInvalidPrimitives {
        fun startActivity(
            caller: Int,
            callingPackage: String?,
            intent: FakeIntent?,
            resolvedType: String?,
            resultTo: FakeBinder?,
            resultWho: String?,
            requestCode: Int,
            startFlags: Int,
            profilerInfo: Boolean,
            options: FakeBundle?
        ): Int
    }

    @Test
    fun startActivitySignatureMatcher_matchesAosp13To15AmAndAtmAndRejectsPrimitives() {
        val amFull = StartActivitySignatureMatcher.resolve(
            MockActivityManagerFull::class.java,
            FakeIntent::class.java,
            FakeBinder::class.java,
            FakeBundle::class.java
        )
        assertEquals("startActivityAsUserWithFeature", amFull?.method?.name)
        assertEquals(true, amFull?.hasCallingFeatureId)
        assertEquals(true, amFull?.hasUserId)

        val atmAsUser = StartActivitySignatureMatcher.resolve(
            MockActivityTaskManagerAsUser::class.java,
            FakeIntent::class.java,
            FakeBinder::class.java,
            FakeBundle::class.java
        )
        assertEquals("startActivityAsUser", atmAsUser?.method?.name)
        assertEquals(true, atmAsUser?.hasCallingFeatureId)
        assertEquals(true, atmAsUser?.hasUserId)

        val atmNoUser = StartActivitySignatureMatcher.resolve(
            MockActivityTaskManagerNoUser::class.java,
            FakeIntent::class.java,
            FakeBinder::class.java,
            FakeBundle::class.java
        )
        assertEquals("startActivity", atmNoUser?.method?.name)
        assertEquals(true, atmNoUser?.hasCallingFeatureId)
        assertEquals(false, atmNoUser?.hasUserId)

        val amLegacy = StartActivitySignatureMatcher.resolve(
            MockActivityManagerLegacy::class.java,
            FakeIntent::class.java,
            FakeBinder::class.java,
            FakeBundle::class.java
        )
        assertEquals("startActivity", amLegacy?.method?.name)
        assertEquals(false, amLegacy?.hasCallingFeatureId)
        assertEquals(false, amLegacy?.hasUserId)

        val invalid = StartActivitySignatureMatcher.resolve(
            MockInvalidPrimitives::class.java,
            FakeIntent::class.java,
            FakeBinder::class.java,
            FakeBundle::class.java
        )
        assertEquals(null, invalid)
    }
}
