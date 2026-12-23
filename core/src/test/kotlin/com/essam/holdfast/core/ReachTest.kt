package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoppedStateTest {
    // Android 16, dumpsys package com.google.android.youtube, shortened.
    private val stock = """
        Packages:
          Package [com.google.android.youtube] (8f2c1d0):
            appId=10147
            flags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA UPDATED_SYSTEM_APP ALLOW_BACKUP ]
            User 0: ceDataInode=483336 deDataInode=270426 installed=true hidden=false suspended=false distractionFlags=0 stopped=true notLaunched=false enabled=1 instant=false virtual=false quarantined=false
              installReason=0
              lastDisabledCaller: com.google.android.partnersetup
            User 10: ceDataInode=0 deDataInode=0 installed=true hidden=false suspended=false distractionFlags=0 stopped=true notLaunched=true enabled=0 instant=false virtual=false quarantined=false

        Shared users:
          SharedUser [com.example.shared] (1):
            User 0:
              gids=[]
    """.trimIndent()

    // The same line as Honor's Android 17 prints it.
    private val honor = "    User 0: ceDataInode=12 deDataInode=34 installed=true hidden=false suspended=false " +
        "distractionFlags=0 stopped=true iAwareStopped=false lastStoppedCaller=android notLaunched=false enabled=0 instant=false virtual=false"

    @Test
    fun readsTheLineOfTheRightUser() {
        assertEquals(StoppedState(stopped = true, neverOpened = false, by = null), StoppedState.parse(stock, 0))
        assertEquals(StoppedState(stopped = true, neverOpened = true, by = null), StoppedState.parse(stock, 10))
        assertNull(StoppedState.parse(stock, 11))
        assertNull(StoppedState.parse("", 0))
    }

    @Test
    fun honorTellsWhoItWas() {
        assertEquals("android", StoppedState.parse(honor, 0)?.by)
        assertNull(StoppedState.parse(honor.replace("Caller=android", "Caller=null"), 0)?.by)
    }

    @Test
    fun honorsOwnFieldIsNotMistakenForAndroids() {
        val running = honor.replace(" stopped=true iAwareStopped=false", " stopped=false iAwareStopped=true")
        assertFalse(assertNotNull(StoppedState.parse(running, 0)).stopped)
    }
}

class ReachPolicyTest {
    private val app = "com.example.chat"
    private val minute = 60_000L

    @Test
    fun wakesAtOnceButDoesNotFightForEver() {
        val policy = ReachPolicy()
        assertEquals(0, policy.waitFor(app, 0))
        for (i in 0L..2L) {
            assertEquals(0, policy.waitFor(app, i * minute))
            policy.onWoken(app, i * minute, ExitCause.VENDOR_MEMORY)
        }
        // Three times within the hour: now it rests until the first of them is an hour old.
        assertEquals(57 * minute, policy.waitFor(app, 3 * minute))
        assertEquals(0, policy.waitFor(app, 60 * minute))
        assertEquals(0, policy.waitFor("com.example.other", 3 * minute))
    }

    /** How often an app is woken in a day if the phone silences it again one second later. */
    private fun wakingsInADay(cause: ExitCause): Int {
        val policy = ReachPolicy()
        var now = 0L
        var count = 0
        while (now < 24 * 60 * minute) {
            val wait = policy.waitFor(app, now)
            if (wait == 0L) {
                policy.onWoken(app, now, cause)
                count++
            }
            now += wait + 1_000
        }
        return count
    }

    @Test
    fun aDayHasALimitTooUnlessItIsAPerson() {
        assertEquals(8, wakingsInADay(ExitCause.VENDOR_CLEAN))
        assertTrue(wakingsInADay(ExitCause.RECENTS) >= 24)
    }

    @Test
    fun whatAPersonStoppedStaysStopped() {
        // "Force stop" on the Settings page, after the app was last used.
        assertTrue(ReachPolicy.isWanted(by = "android", ExitCause.FORCE_STOP, exitAt = 200, usedAt = 100))
        assertTrue(ReachPolicy.isWanted(by = "com.android.shell", ExitCause.VENDOR_MEMORY, exitAt = 200, usedAt = 100))
    }

    @Test
    fun whatThePhoneStoppedIsWoken() {
        for (cause in listOf(ExitCause.RECENTS, ExitCause.VENDOR_CLEAN, ExitCause.VENDOR_MEMORY, ExitCause.VENDOR_POWER)) {
            assertFalse(ReachPolicy.isWanted(by = "android", cause, exitAt = 200, usedAt = 100), "$cause")
        }
    }

    @Test
    fun anOldRecordProvesNothing() {
        // Stopped by hand last week, opened yesterday, silenced by the phone since.
        assertFalse(ReachPolicy.isWanted(by = null, ExitCause.FORCE_STOP, exitAt = 1 * minute, usedAt = 2 * minute))
        assertFalse(ReachPolicy.isWanted(by = null, null, exitAt = 0, usedAt = 2 * minute))
    }

    @Test
    fun stoppedWhileItWasOnTheScreen() {
        // Its end is what the system then notes as its last use, a moment later.
        assertTrue(ReachPolicy.isWanted(by = null, ExitCause.FORCE_STOP, exitAt = 1 * minute, usedAt = 1 * minute + 400))
    }
}
