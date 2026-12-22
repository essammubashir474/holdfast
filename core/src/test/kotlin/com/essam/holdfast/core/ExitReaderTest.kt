package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExitReaderTest {
    /** The reasons below were copied from an Honor's own log. */
    @Test
    fun honorsMemoryManagerIsRecognised() {
        for (text in listOf(
            "iAwareF[LowMem](started-services) -1ms",
            "iAwareR[LowMemQuick](cch-empty) -1ms",
            "iAwareF[CachedClean](cch-empty) -1ms",
        )) {
            assertEquals(ExitCause.VENDOR_MEMORY, ExitReader.classify(13, text), text)
        }
    }

    @Test
    fun closeAllIsRecognised() {
        // Honor's button, from logs of MagicOS 10 and 11; then plain Android's.
        assertEquals(ExitCause.RECENTS, ExitReader.classify(10, "[FORCE STOP] stop com.example due to from pid 3179 (system) iAwareF[SystemManager] 28613ms"))
        assertEquals(ExitCause.RECENTS, ExitReader.classify(10, "FORCE STOP by iAware SystemManager"))
        assertEquals(ExitCause.RECENTS, ExitReader.classify(10, "[REMOVE TASK] remove task"))
    }

    @Test
    fun theCleanUpAfterScreenOffIsItsOwnThing() {
        assertEquals(ExitCause.VENDOR_CLEAN, ExitReader.classify(13, "iAwareR[SmartClean] (fg-service)"))
    }

    @Test
    fun theBatteryManagerIsRecognised() {
        assertEquals(ExitCause.VENDOR_POWER, ExitReader.classify(10, "[FORCE STOP] stop com.example due to high_power_clean_from_hsm"))
        assertEquals(ExitCause.VENDOR_POWER, ExitReader.classify(13, "PG hibernation"))
        // "pg" inside another word means nothing.
        assertEquals(ExitCause.OTHER, ExitReader.classify(13, "upgrade"))
    }

    @Test
    fun memoryKillsInAllTheirDialects() {
        for (tag in listOf("LowMemPsi", "AK-LowMem", "AK-SwapFull", "LowMemoryKill", "AK-Camera")) {
            assertEquals(ExitCause.VENDOR_MEMORY, ExitReader.classify(2, "iAwareF[$tag](fg-service) -1ms"), tag)
        }
    }

    @Test
    fun forceStopIsRecognised() {
        assertEquals(ExitCause.FORCE_STOP, ExitReader.classify(10, "stop com.example.app due to from pid 4242"))
    }

    @Test
    fun anUpdateIsNotAKill() {
        val cause = ExitReader.classify(10, "stop com.example.keyboard due to killDueToPackageUpdate")
        assertEquals(ExitCause.APP_CHANGED, cause)
        assertFalse(cause.isKill)
        assertEquals(ExitCause.APP_CHANGED, ExitReader.classify(16, "stop com.google.android.gms due to installPackageLI"))
    }

    @Test
    fun androidsOwnTidyingIsRecognised() {
        assertEquals(ExitCause.TIDY_UP, ExitReader.classify(13, "too many empty"))
        assertEquals(ExitCause.TIDY_UP, ExitReader.classify(13, "isolated not needed"))
        assertEquals(ExitCause.LOW_MEMORY, ExitReader.classify(3, null))
    }

    @Test
    fun faultsOfTheAppAreNotKills() {
        assertEquals(ExitCause.CRASH, ExitReader.classify(4, "crash"))
        assertEquals(ExitCause.NOT_RESPONDING, ExitReader.classify(6, "bg anr"))
        assertEquals(ExitCause.EXITED, ExitReader.classify(1, null))
        assertFalse(ExitCause.CRASH.isKill)
        assertTrue(ExitCause.VENDOR_MEMORY.isKill)
    }

    @Test
    fun anUnknownCodeDoesNotThrow() {
        assertEquals(ExitCause.UNKNOWN, ExitReader.classify(0, null))
        assertEquals(ExitCause.UNKNOWN, ExitReader.classify(999, ""))
    }
}
