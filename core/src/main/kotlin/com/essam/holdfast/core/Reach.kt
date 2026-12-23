package com.essam.holdfast.core

/**
 * What the system knows about the "stopped" state of an app, read from `dumpsys package <name>`.
 * Android delivers no push message to a stopped app until something starts it.
 */
data class StoppedState(
    val stopped: Boolean,
    /** Installed, but never opened. Android keeps such apps stopped, and rightly so. */
    val neverOpened: Boolean,
    /** Who asked for it. Only Honor's Android writes that down. */
    val by: String?,
) {
    companion object {
        private val BY = Regex("""\blastStoppedCaller=(\S+)""")

        /** Null when the text says nothing about [userId]. */
        fun parse(dump: String, userId: Int): StoppedState? {
            // "    User 0: ceDataInode=1 installed=true ... stopped=true notLaunched=false enabled=0"
            val line = dump.lineSequence().firstOrNull { it.trimStart().startsWith("User $userId:") && " stopped=" in it }
                ?: return null
            return StoppedState(
                stopped = " stopped=true" in line,
                neverOpened = " notLaunched=true" in line,
                by = BY.find(line)?.groupValues?.get(1)?.takeUnless { it == "null" },
            )
        }
    }
}

/**
 * Apps that are not kept may end, but they are to get their messages.
 *
 * Some phones do not simply end an app they find superfluous, they force-stop it, and it stays
 * silent until somebody opens it by hand. This decides which of them to start once, out of sight,
 * so that messages reach it again, and how often to do so.
 */
class ReachPolicy {
    private class Waking(val at: Long, val byPerson: Boolean)

    private val woken = HashMap<String, ArrayDeque<Waking>>()

    /**
     * How long to wait before waking [app]. The first few times it is done at once. A phone that
     * keeps silencing the same app is not worth a fight around the clock: every wake-up is a start
     * of that app, for which nobody has asked.
     */
    fun waitFor(app: String, now: Long): Long {
        val all = woken[app] ?: return 0
        while (all.isNotEmpty() && all.first().at <= now - DAY_MS) all.removeFirst()
        val lastHour = all.filter { it.at > now - HOUR_MS }
        // "Close all" is pressed by a person, who still wants the messages afterwards.
        val byPhone = all.filter { !it.byPerson }
        return maxOf(
            if (lastHour.size < PER_HOUR) 0 else lastHour[lastHour.size - PER_HOUR].at + HOUR_MS - now,
            if (byPhone.size < PER_DAY) 0 else byPhone[byPhone.size - PER_DAY].at + DAY_MS - now,
        )
    }

    fun onWoken(app: String, now: Long, cause: ExitCause) {
        woken.getOrPut(app) { ArrayDeque() }.addLast(Waking(now, cause == ExitCause.RECENTS))
    }

    companion object {
        /** An app nobody has opened for this long will not be missed. */
        const val USED_WITHIN_MS = 30L * 24 * 60 * 60_000

        private const val HOUR_MS = 60 * 60_000L
        private const val DAY_MS = 24 * HOUR_MS
        private const val PER_HOUR = 3
        private const val PER_DAY = 8

        /** Ending an app that is on the screen counts as its last use, too. */
        private const val SAME_MOMENT_MS = 10_000L

        /** Where a person, or a tool a person has set up, stops an app on purpose. */
        private val BY_HAND = setOf("com.android.settings", "com.android.shell")

        /**
         * True when the app is silent because somebody wanted it so.
         *
         * @param by who asked for the stop, if the system tells
         * @param exit how the app last ended, and
         * @param exitAt when that was; on the same clock as
         * @param usedAt when it was last opened
         */
        fun isWanted(by: String?, exit: ExitCause?, exitAt: Long, usedAt: Long): Boolean = when {
            by in BY_HAND -> true
            // An older record is about an earlier stop: the app has been opened since.
            exit == null || exitAt < usedAt - SAME_MOMENT_MS -> false
            // The phone's cleaners sign their work. An unsigned one came from the Settings page.
            else -> exit == ExitCause.FORCE_STOP
        }
    }
}
