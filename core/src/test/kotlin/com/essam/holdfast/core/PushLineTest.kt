package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PushLineTest {
    // From an emulator, December 2026, with the device number taken out.
    private val up = """
        SERVICE com.google.android.gms/.gcm.GcmService 2d10bf5 pid=6955 user=0
          Client:
            DeviceID: 0
            connected=mtalk.google.com/74.125.206.188,port=5228
            streamId=3/2,connects=1,failedLogins=0,lastConnectionDurationS=0
            connectTime=33:23/00:00
            Heartbeat: alarm(23:46 initial: 1750s)

            Fallback mode: FALLBACK_NONE
            Is client connected: true

            --- 24-Hour Hourly Activity & Anomaly Summary ---
            Hour (UTC)  | Conns | Drops | Primary Error               | HiPri | Delay | MaxLat | HB>2s
              (No hourly activity recorded in past 24 hours)

            --- Outage & Incident History (Last 10 Episodes) ---
    """.trimIndent()

    @Test
    fun aHealthyLine() {
        val line = assertNotNull(PushLine.parse(up))
        assertTrue(line.connected)
        assertEquals((33 * 60 + 23) * 1000L, line.upForMs)
        assertEquals(1_750_000L, line.heartbeatMs)
        assertEquals(0, line.dropsToday)
        assertEquals(0, line.delayedToday)
    }

    @Test
    fun aBrokenLine() {
        val line = assertNotNull(PushLine.parse(up.replace("Is client connected: true", "Is client connected: false")))
        assertFalse(line.connected)
        assertNull(line.upForMs)
    }

    @Test
    fun theHourlyRecordIsAddedUp() {
        val rows = """
            12-22 18:00 |     3 |     2 | SocketTimeout               |    14 |     5 |  9m02s |     1
            12-22 19:00 |     1 |     0 | -                           |     7 |     1 |    45s |     0
        """.trimIndent()
        val line = assertNotNull(PushLine.parse(up.replace("(No hourly activity recorded in past 24 hours)", "\n$rows\n")))
        assertEquals(2, line.dropsToday)
        assertEquals(6, line.delayedToday)
    }

    @Test
    fun anOlderVersionWithoutARecord() {
        val old = up.substringBefore("--- 24-Hour")
        val line = assertNotNull(PushLine.parse(old))
        assertTrue(line.connected)
        assertNull(line.dropsToday)
    }

    @Test
    fun somethingElseEntirely() {
        assertNull(PushLine.parse(""))
        assertNull(PushLine.parse("No services match: com.google.android.gms/.gcm.GcmService"))
    }

    @Test
    fun clocks() {
        assertEquals(3_723_000L, PushLine.clock("1:02:03"))
        assertEquals(5_000L, PushLine.clock("00:05"))
        assertNull(PushLine.clock("x"))
    }
}
