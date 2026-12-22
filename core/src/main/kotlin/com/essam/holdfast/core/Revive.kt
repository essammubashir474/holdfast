package com.essam.holdfast.core

/** What to do about an app whose process is gone. */
sealed interface Plan {
    /** Bring it back after [delayMs]. */
    data class Wake(val delayMs: Long) : Plan

    /** Leave it alone until the user opens it, or until [untilMs] has passed. */
    data class Leave(val why: Why, val untilMs: Long = Long.MAX_VALUE) : Plan

    enum class Why {
        USER_STOPPED_IT,
        KEEPS_CRASHING,

        /** It lives in a work profile that is switched off. */
        PROFILE_OFF,
    }
}

/**
 * Decides when a protected app is brought back.
 *
 * Two things must never happen: fighting the user (they pressed "Force stop" on purpose), and
 * spinning (an app that crashes on start, or a phone that is truly out of memory, would otherwise
 * keep the processor busy for ever). So the first few returns are immediate, and an app that is
 * ended again and again soon after its return waits longer each time, up to five minutes. Once it
 * has lived for two minutes, all is forgiven.
 *
 * One instance per app; not thread-safe, the guard calls it from one thread.
 */
class RevivePolicy {
    private var streak = 0
    private var sweeps = 0

    /** Since when it runs. After an end the time of that, until its return is noticed. */
    private var aliveSince = LONG_AGO
    private val crashes = ArrayDeque<Long>()
    private var misses = 0

    /**
     * @param now a clock that keeps counting while the phone sleeps
     * @param userIsStopping true when the app was force-stopped from its Settings page
     */
    fun onGone(cause: ExitCause, now: Long, userIsStopping: Boolean): Plan {
        if (cause == ExitCause.FORCE_STOP && userIsStopping) {
            aliveSince = LONG_AGO
            return Plan.Leave(Plan.Why.USER_STOPPED_IT)
        }
        if (aliveSince == LONG_AGO || now - aliveSince >= SETTLED_MS) {
            streak = 0
            sweeps = 0
        }
        aliveSince = now
        // "Close all" is a person pressing a button: no waiting, whatever came before. More often
        // than a person would press it, it is some cleaner that signs the same way.
        if (cause == ExitCause.RECENTS && sweeps++ < SWEEPS_AT_ONCE) return Plan.Wake(STEPS[0])
        val wait = STEPS[minOf(streak++, STEPS.size - 1)]
        return when (cause) {
            ExitCause.CRASH, ExitCause.NOT_RESPONDING -> {
                crashes.addLast(now)
                crashes.forget(before = now - CRASH_WINDOW_MS)
                if (crashes.size >= CRASH_LIMIT) {
                    crashes.clear()
                    Plan.Leave(Plan.Why.KEEPS_CRASHING, now + CRASH_PAUSE_MS)
                } else {
                    // A crash is the app's own fault: give it more air than a kill.
                    Plan.Wake(maxOf(CRASH_WAIT_MS, wait))
                }
            }
            // An update kills the process first and replaces the files afterwards.
            ExitCause.APP_CHANGED -> Plan.Wake(maxOf(UPDATE_WAIT_MS, wait))
            else -> Plan.Wake(wait)
        }
    }

    /** The wake-up was sent, but the process did not appear. */
    fun onWakeFailed(): Plan = Plan.Wake(MISS_STEPS[minOf(misses++, MISS_STEPS.size - 1)])

    /** Something has changed that may let the next wake-up through. */
    fun forgiveMisses() {
        misses = 0
    }

    /** The app is running again. */
    fun onBack(now: Long) {
        misses = 0
        aliveSince = now
    }

    private fun ArrayDeque<Long>.forget(before: Long) {
        while (isNotEmpty() && first() < before) removeFirst()
    }

    private companion object {
        const val LONG_AGO = Long.MIN_VALUE

        /** Wait before the return, by the number of times it did not last. */
        val STEPS = longArrayOf(150, 150, 150, 500, 1_000, 2_500, 5_000, 10_000, 30_000, 60_000, 300_000)

        /**
         * An app that has lived this long counts as settled. Not longer: Honor's clean-up comes
         * every ten minutes, and an app it takes every time is to be back at once every time.
         */
        const val SETTLED_MS = 2 * 60_000L

        const val SWEEPS_AT_ONCE = 5

        /** Wait before the next attempt when a wake-up had no effect. */
        val MISS_STEPS = longArrayOf(500, 2_000, 8_000, 30_000, 120_000, 600_000)

        const val CRASH_LIMIT = 4
        const val CRASH_WAIT_MS = 3_000L
        const val CRASH_WINDOW_MS = 30 * 60_000L
        const val CRASH_PAUSE_MS = 2 * 60 * 60_000L

        const val UPDATE_WAIT_MS = 5_000L
    }
}
