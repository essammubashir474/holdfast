package com.essam.holdfast.core

/** Why a process ended, in terms a person can act on. */
enum class ExitCause(val isKill: Boolean) {
    /** Swiped away or swept up by "close all" in the recent-apps screen. */
    RECENTS(true),

    /** "Force stop": from the Settings page, or by a system component. */
    FORCE_STOP(true),

    /** The phone maker's memory manager (iAware on Honor and Huawei). */
    VENDOR_MEMORY(true),

    /** The phone maker's battery manager (PowerGenie on Honor and Huawei). */
    VENDOR_POWER(true),

    /** The phone maker's clean-up that runs shortly after the screen goes off. */
    VENDOR_CLEAN(true),

    /** Android ran out of memory. */
    LOW_MEMORY(true),

    /** Android's normal tidying of processes nobody uses. */
    TIDY_UP(true),

    /** Killed while frozen, or for using too much in the background. */
    RESTRICTED(true),

    CRASH(false),
    NOT_RESPONDING(false),

    /** The process ended by itself. */
    EXITED(false),

    /** The app was updated, changed or had a permission changed. */
    APP_CHANGED(false),

    OTHER(true),
    UNKNOWN(true);

    companion object
}

object ExitReader {
    // android.app.ApplicationExitInfo.REASON_*
    private const val EXIT_SELF = 1
    private const val SIGNALED = 2
    private const val LOW_MEMORY = 3
    private const val CRASH = 4
    private const val CRASH_NATIVE = 5
    private const val ANR = 6
    private const val INIT_FAILURE = 7
    private const val PERMISSION_CHANGE = 8
    private const val EXCESSIVE_USE = 9
    private const val USER_REQUESTED = 10
    private const val USER_STOPPED = 11
    private const val DEPENDENCY_DIED = 12
    private const val OTHER = 13
    private const val FREEZER = 14
    private const val PACKAGE_STATE_CHANGE = 15
    private const val PACKAGE_UPDATED = 16

    private val PG = Regex("""\bpg\b""")

    /**
     * The vendor's own words come first: a maker's cleaner reports itself under generic codes
     * ("other", "user requested"), and only the description tells it apart.
     */
    fun classify(reason: Int, description: String?): ExitCause {
        val d = description.orEmpty().lowercase()
        when {
            // "iAwareF[<who asked for it>](<state>) ...": the part in brackets tells the story.
            "iaware" in d -> return when {
                // The button in the recent-apps screen works through the "system manager".
                "systemmanager" in d || "userclean" in d -> ExitCause.RECENTS
                "smartclean" in d -> ExitCause.VENDOR_CLEAN
                "powergenie" in d -> ExitCause.VENDOR_POWER
                else -> ExitCause.VENDOR_MEMORY
            }
            "high_power" in d || "powergenie" in d || "hibernat" in d || PG.containsMatchIn(d) ->
                return ExitCause.VENDOR_POWER
            "remove task" in d || "removetask" in d || "onekeyclean" in d || "one key" in d ->
                return ExitCause.RECENTS
        }
        return when (reason) {
            EXIT_SELF -> ExitCause.EXITED
            SIGNALED -> ExitCause.OTHER
            LOW_MEMORY -> ExitCause.LOW_MEMORY
            CRASH, CRASH_NATIVE, INIT_FAILURE -> ExitCause.CRASH
            ANR -> ExitCause.NOT_RESPONDING
            PERMISSION_CHANGE, PACKAGE_STATE_CHANGE, PACKAGE_UPDATED -> ExitCause.APP_CHANGED
            EXCESSIVE_USE, FREEZER -> ExitCause.RESTRICTED
            USER_REQUESTED, USER_STOPPED -> when {
                "installpackage" in d || "deletepackage" in d || "package update" in d ||
                    "killduetopackageupdate" in d -> ExitCause.APP_CHANGED
                "kill background" in d -> ExitCause.TIDY_UP
                else -> ExitCause.FORCE_STOP
            }
            DEPENDENCY_DIED -> ExitCause.OTHER
            OTHER -> when {
                "too many" in d || "empty" in d || "cached" in d || "isolated not needed" in d ||
                    "trim" in d -> ExitCause.TIDY_UP
                "memory" in d || "lowmem" in d -> ExitCause.LOW_MEMORY
                else -> ExitCause.OTHER
            }
            else -> ExitCause.UNKNOWN
        }
    }
}
