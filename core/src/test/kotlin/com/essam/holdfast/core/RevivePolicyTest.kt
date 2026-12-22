package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RevivePolicyTest {
    private val minute = 60_000L

    private fun RevivePolicy.kill(now: Long, cause: ExitCause = ExitCause.VENDOR_MEMORY): Long =
        assertIs<Plan.Wake>(onGone(cause, now, userIsStopping = false)).delayMs

    @Test
    fun aKillIsAnsweredAtOnce() {
        for (cause in listOf(ExitCause.VENDOR_MEMORY, ExitCause.RECENTS, ExitCause.VENDOR_POWER, ExitCause.UNKNOWN)) {
            assertTrue(RevivePolicy().kill(0, cause) <= 200, "$cause")
        }
    }

    @Test
    fun threeKillsInNineSecondsAreAllAnsweredAtOnce() {
        // Seen on an Honor: its memory manager ended a messenger at 0, 2.4 and 8.3 seconds.
        val policy = RevivePolicy()
        assertEquals(listOf(150L, 150L, 150L), listOf(0L, 2_400L, 8_300L).map { policy.kill(it) })
    }

    @Test
    fun anEndlessSeriesOfKillsBacksOff() {
        val policy = RevivePolicy()
        val delays = (0 until 14).map { policy.kill(it * 1_000L) }
        assertEquals(delays.sorted(), delays)
        assertEquals(5 * minute, delays.last())
    }

    /** Runs the policy against its own waits, which is what happens on a phone. */
    private fun startsInANight(livesFor: Long, cause: ExitCause = ExitCause.VENDOR_MEMORY): Int {
        val policy = RevivePolicy()
        var now = 0L
        var starts = 0
        while (now < 8 * 60 * minute) {
            now += policy.kill(now, cause) + 300
            policy.onBack(now)
            starts++
            now += livesFor
        }
        return starts
    }

    @Test
    fun anAppThatNeverLastsDoesNotKeepThePhoneBusyAllNight() {
        for (life in listOf(300L, 1_500L, 5_000L, 20_000L, 60_000L)) {
            val starts = startsInANight(life)
            assertTrue(starts <= 110, "$starts starts when it lives $life ms")
        }
        // Some cleaner that signs like the "close all" button is not a person pressing it all night.
        assertTrue(startsInANight(1_500, ExitCause.RECENTS) <= 110)
    }

    @Test
    fun aCleanUpEveryTenMinutesIsAlwaysAnsweredAtOnce() {
        val policy = RevivePolicy()
        for (round in 1..20) {
            assertTrue(policy.kill(round * 10 * minute, ExitCause.VENDOR_CLEAN) <= 200, "round $round")
            policy.onBack(round * 10 * minute + 500)
        }
    }

    @Test
    fun severalSweepsInARowAreStillAnsweredAtOnce() {
        val policy = RevivePolicy()
        repeat(5) { assertTrue(policy.kill(it * 10_000L, ExitCause.RECENTS) <= 200) }
    }

    @Test
    fun closeAllNeverHasToWait() {
        val policy = RevivePolicy()
        repeat(12) { policy.kill(it * 1_000L) }
        assertTrue(policy.kill(13_000, ExitCause.RECENTS) <= 200)
    }

    @Test
    fun afterAQuietSpellTheNextKillIsFastAgain() {
        val policy = RevivePolicy()
        repeat(12) { policy.kill(it * 1_000L) }
        assertTrue(policy.kill(5 * minute) <= 200)
    }

    @Test
    fun aDeliberateForceStopIsRespected() {
        val plan = RevivePolicy().onGone(ExitCause.FORCE_STOP, 0, userIsStopping = true)
        assertEquals(Plan.Leave(Plan.Why.USER_STOPPED_IT), plan)
    }

    @Test
    fun aForceStopNobodyAskedForIsUndone() {
        // Honor's cleaner force-stops too; only the user's own action counts as a wish.
        assertTrue(RevivePolicy().kill(0, ExitCause.FORCE_STOP) <= 200)
    }

    @Test
    fun onlyAForceStopCanBeAWish() {
        // The Settings app may be open by chance while the cleaner does its work.
        val plan = RevivePolicy().onGone(ExitCause.VENDOR_MEMORY, 0, userIsStopping = true)
        assertIs<Plan.Wake>(plan)
    }

    @Test
    fun aCrashLoopIsNotFed() {
        val policy = RevivePolicy()
        val plans = (1..4).map { policy.onGone(ExitCause.CRASH, it * minute, false) }
        assertTrue(plans.take(3).all { it is Plan.Wake })
        val last = assertIs<Plan.Leave>(plans.last())
        assertEquals(Plan.Why.KEEPS_CRASHING, last.why)
        assertTrue(last.untilMs > 4 * minute)
    }

    @Test
    fun aSingleCrashStillGetsMoreAirThanAKill() {
        assertTrue(RevivePolicy().kill(0, ExitCause.CRASH) > RevivePolicy().kill(0))
    }

    @Test
    fun oldCrashesAreForgotten() {
        val policy = RevivePolicy()
        val plans = (1..8).map { policy.onGone(ExitCause.CRASH, it * 20 * minute, false) }
        assertTrue(plans.all { it is Plan.Wake }, plans.toString())
    }

    @Test
    fun anUpdateGetsTimeToFinish() {
        assertTrue(RevivePolicy().kill(0, ExitCause.APP_CHANGED) >= 5_000)
    }

    @Test
    fun aFailedWakeUpIsRetriedWithLongerAndLongerPauses() {
        val policy = RevivePolicy()
        val delays = (1..8).map { assertIs<Plan.Wake>(policy.onWakeFailed()).delayMs }
        assertEquals(delays.sorted(), delays)
        assertTrue(delays.first() <= 500)
        assertEquals(10 * minute, delays.last())
        policy.onBack(0)
        assertEquals(delays.first(), assertIs<Plan.Wake>(policy.onWakeFailed()).delayMs)
    }
}
