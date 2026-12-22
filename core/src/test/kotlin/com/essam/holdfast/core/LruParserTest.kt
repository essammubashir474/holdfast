package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LruParserTest {
    // Lines as Android 16 prints them.
    private val dump = """
        ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)
          Activities:
          #68: fg     TOP  LCMNFUAT 1354:com.google.android.apps.nexuslauncher/u0a182 act:activities|recents
          #67: prev   SVC  -------- 1328:com.android.settings/1000 act:activities|recents
          Other:
          #66: cch+ 5 CEM  -------- 7714:com.google.android.googlequicksearchbox:search/u0a149
          #64: vis    BFGS ---NFU-T 6955:com.google.android.gms/u0a148
          #43: cch+15 CEM  -------- 6564:com.android.vending:quick_launch/u0a145
          # 2: prcp   TRNB -------- 5166:com.google.android.deskclock/u0a162
          # 1: svcb   SVC  -------- 4321:com.example.chat/u10a223
          # 0: ntv    NONE -------- 77:init/0
    """.trimIndent()

    @Test
    fun readsEveryProcessLineAndNothingElse() {
        val procs = LruParser.parse(dump)
        assertEquals(listOf(1354, 1328, 7714, 6955, 6564, 5166, 4321, 77), procs.map { it.pid })
    }

    @Test
    fun rankWithABlankInsideIsStillRead() {
        val p = assertNotNull(LruParser.parse(dump).find { it.pid == 7714 })
        assertEquals(Rank.CACHED, p.rank)
        assertEquals("CEM", p.state)
        assertEquals("com.google.android.googlequicksearchbox:search", p.name)
        assertEquals(10149, p.uid)
        assertTrue(p.rank.isSpare)
        assertFalse(p.rank.isHeld)
    }

    @Test
    fun aPinnedProcessCountsAsHeld() {
        val p = assertNotNull(LruParser.parse(dump).find { it.pid == 5166 })
        assertEquals(Rank.PERCEPTIBLE, p.rank)
        assertEquals("TRNB", p.state)
        assertTrue(p.rank.isHeld)
    }

    @Test
    fun aServiceProcessIsNotHeld() {
        // Exactly the kind Honor's memory manager was seen killing on the phone.
        val p = assertNotNull(LruParser.parse(dump).find { it.pid == 4321 })
        assertEquals(Rank.SERVICE_B, p.rank)
        assertFalse(p.rank.isHeld)
        assertEquals(10, p.userId)
        assertEquals(1_010_223, p.uid)
    }

    @Test
    fun systemUidsAreKeptAsTheyAre() {
        assertEquals(1000, LruParser.parse(dump).find { it.pid == 1328 }?.uid)
    }

    @Test
    fun isolatedChildBelongsToItsApp() {
        val line = "  #20: vis    BFGS -------- 9001:com.android.chrome:sandboxed_process0:org.chromium.content.app.SandboxedProcessService0:0/u0a150i12"
        val p = assertNotNull(LruParser.parseLine(line))
        assertEquals(10150, p.ownerUid)
        assertEquals(99012, p.uid)
        assertTrue(p.isIsolated)
    }

    @Test
    fun survivesAnExtraOrMissingColumn() {
        val extra = assertNotNull(LruParser.parseLine("  # 5: svc    SVC  -------- HN 42:com.example/u0a7"))
        assertEquals(Rank.SERVICE, extra.rank)
        assertEquals(42, extra.pid)
        val missing = assertNotNull(LruParser.parseLine("  # 5: cch+ 5 CEM  42:com.example/u0a7"))
        assertEquals(Rank.CACHED, missing.rank)
    }

    @Test
    fun rubbishIsIgnored() {
        assertNull(LruParser.parseLine(""))
        assertNull(LruParser.parseLine("  Other:"))
        assertNull(LruParser.parseLine("Permission Denial: can't dump activity from pid=1, uid=2"))
        assertNull(LruParser.parseLine("  #1: fg TOP LCM x:y/z"))
        assertEquals(emptyList(), LruParser.parse("Permission Denial"))
    }
}
