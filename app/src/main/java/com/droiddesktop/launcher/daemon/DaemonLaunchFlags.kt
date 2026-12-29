package com.droiddesktop.launcher.daemon

/**
 * Pure JVM-testable Intent flag builders and Binder result checks for freeform launches.
 * Every launch/restore/HOME-minimize path includes [FLAG_ACTIVITY_NO_ANIMATION] (`0x00010000`)
 * so OEM ROMs (e.g., XOS 14) do not run a mismatched slide-left transition.
 */
object DaemonLaunchFlags {
    const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    const val FLAG_ACTIVITY_MULTIPLE_TASK = 0x08000000
    const val FLAG_ACTIVITY_REORDER_TO_FRONT = 0x00020000
    const val FLAG_ACTIVITY_NO_ANIMATION = 0x00010000

    const val LAUNCH_FREEFORM_FLAGS =
        FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_MULTIPLE_TASK or FLAG_ACTIVITY_NO_ANIMATION

    const val RESTORE_FREEFORM_FLAGS =
        FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_REORDER_TO_FRONT or FLAG_ACTIVITY_NO_ANIMATION

    const val HOME_MINIMIZE_FLAGS =
        FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_NO_ANIMATION

    fun buildLaunchFlags(isRestore: Boolean): Int =
        if (isRestore) RESTORE_FREEFORM_FLAGS else LAUNCH_FREEFORM_FLAGS

    fun toHexString(flags: Int): String = "0x${flags.toUInt().toString(16)}"

    // Matches AOSP 13-15 ActivityManager.isStartResultSuccessful (0..99).
    // Codes 100..199 are non-fatal errors (e.g., START_SWITCHES_CANCELED=100, START_ABORTED=102).
    fun isStartSuccess(resultCode: Int): Boolean = resultCode in 0..99
}
