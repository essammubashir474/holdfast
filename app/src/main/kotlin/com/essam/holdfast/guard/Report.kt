package com.essam.holdfast.guard

import android.content.Context
import android.os.Build
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.GuardState
import com.essam.holdfast.sys.Sys
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What a phone does to its apps, as a text file for somebody who is to help from afar.
 *
 * It names the kept apps, and says when and why they ended. Everything about other apps is
 * counted without names. Written only when the owner asks for it, and sent nowhere by itself.
 */
class Report(private val context: Context) {
    private val out = StringBuilder()
    private val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)

    /** Takes some seconds. Must not run on the guard's thread. */
    fun write(state: GuardState, events: List<Entry>, alarms: List<Late>): File {
        phone()
        guard(state)
        apps(state)
        journal(events)
        alarms(alarms)
        everybody()
        line()
        job()
        return File(context.filesDir, "report").apply { mkdirs() }.resolve("holdfast-report.txt")
            .apply { writeText(out.toString()) }
    }

    private fun title(text: String) {
        out.append("\n== ").append(text).append('\n')
    }

    private fun line(text: String) {
        out.append(text).append('\n')
    }

    private fun phone() {
        line("Holdfast ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), written ${time.format(Date())}")
        line("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.DISPLAY}, patch ${Build.VERSION.SECURITY_PATCH}")
        for (name in PROPERTIES) property(name)?.let { line("$name = $it") }
    }

    private fun property(name: String): String? = runCatching {
        ProcessBuilder("/system/bin/getprop", name).start().inputStream.bufferedReader().readText().trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun guard(s: GuardState) {
        title("guard")
        line("up since ${time.format(Date(s.runningSince))}")
        line("look=${s.canLook} pin=${s.canPin} watch=${s.canWatch} listening=${s.listening} trouble=[${s.trouble}]")
        line("reach=${s.reach} silenced=${s.silenced.size} noDoze=${s.noDoze} canNoDoze=${s.canNoDoze} anchor=${s.anchor}")
        line("deep sleep: " + Sys.dump("deviceidle").orEmpty().lineSequence().filter { l -> SLEEP_FACTS.any { it in l } }.joinToString { it.trim() })
    }

    private fun apps(s: GuardState) {
        title("kept apps")
        val lru = Sys.dump("activity", "lru").orEmpty().lines()
        for (a in s.apps) {
            line(
                "${a.key} grip=${a.grip} alive=${a.alive} held=${a.held} tied=${a.tied}" +
                    " frozen=${if (s.canSeeFrost) a.frozen else "?"} exempt=${a.exempt}" +
                    " stuck=${a.stuck} left=${a.left} routes=${a.routes} gone=${a.goneToday} woken=${a.wokenToday}" +
                    " messages=${a.messagesToday} late=${a.lateToday} median=${a.medianDelayMs}",
            )
            val pkg = AppKey.parse(a.key).pkg
            lru.filter { ":$pkg/" in it || ":$pkg:" in it }.forEach { line("   ${it.trim()}") }
        }
        lru.filter { ":com.google.android.gms" in it || ":${context.packageName}" in it }.forEach { line("   ${it.trim()}") }
        for (a in s.apps) {
            val app = AppKey.parse(a.key)
            val ends = runCatching { Sys.exits(app.pkg, 0, app.userId, 12) }.getOrDefault(emptyList())
            if (ends.isNotEmpty()) line("ends of ${a.key}:")
            for (e in ends) {
                line("   ${time.format(Date(e.timestamp))} ${e.processName.removePrefix(app.pkg)} reason=${e.reason} importance=${e.importance} ${e.description}")
            }
        }
    }

    private fun journal(events: List<Entry>) {
        title("journal, newest first")
        for (e in events) line("${time.format(Date(e.at))} ${e.kind} ${e.app} ${e.value} ${e.detail} ${e.text}".trim())
    }

    private fun alarms(alarms: List<Late>) {
        title("regular looks, how late the alarm came")
        for (a in alarms) line("${time.format(Date(a.at))} after ${a.plannedMs / 1000} s, ${a.lateMs / 1000} s late")
    }

    /** How this phone ends apps in general: reasons and ranks, but no names. */
    private fun everybody() {
        title("how all apps ended, counted")
        val dump = Sys.dump("activity", "exit-info", timeoutMs = 15_000).orEmpty()
        val reason = Regex("""reason=(\d+) \(([^)]*)\) subreason=(\d+)""")
        val counts = HashMap<String, Int>()
        for (record in dump.split("ApplicationExitInfo #").drop(1)) {
            val why = reason.find(record)?.let { "${it.groupValues[1]}/${it.groupValues[3]} ${it.groupValues[2]}" } ?: continue
            val importance = record.substringAfter("importance=", "?").substringBefore(' ')
            val words = record.substringAfter("description=", "").lineSequence().first().substringBefore(" state=").trim()
                // Names and numbers make every line different, and are nobody's business.
                .replace(NAME, "<app>").replace(Regex("""-?\d+"""), "#")
            counts.merge("$why importance=$importance $words", 1, Int::plus)
        }
        counts.entries.sortedByDescending { it.value }.take(80).forEach { line("${it.value} x ${it.key}") }
    }

    private fun line() {
        title("Google's message line")
        val dump = Sys.dump("activity", "service", "com.google.android.gms/.gcm.GcmService", timeoutMs = 10_000)
        if (dump == null) {
            line("no answer")
            return
        }
        val lines = dump.lines()
        lines.filter { l -> LINE_FACTS.any { it in l } }.take(20).forEach { line(it.trim()) }
        lines.filter { HOURLY.containsMatchIn(it) }.take(30).forEach { line(it.trim()) }
        // The connection's own events. Those that name an app are left out.
        lines.filter { l -> " net=" in l && LINE_EVENTS.any { it in l } }.takeLast(60).forEach { line(it.trim()) }
    }

    /** Honor lets the jobs of apps under its "automatic management" wait for a condition of its own. */
    private fun job() {
        title("our own job")
        val dump = Sys.dump("jobscheduler", context.packageName, timeoutMs = 8_000).orEmpty()
        dump.lines().filter { "onstraints" in it || "tandby bucket" in it }.take(12).forEach { line(it.trim()) }
    }

    /** One regular look: when it came, how long after the one before it was planned, and how late it was. */
    class Late(val at: Long, val plannedMs: Long, val lateMs: Long)

    private companion object {
        val SLEEP_FACTS = listOf(" light_after_inactive_to=", " inactive_to=", "mState=", "mLightState=", "mLightEnabled=")
        val PROPERTIES = listOf(
            "ro.build.version.magic", "ro.build.version.emui", "ro.product.locale.region", "ro.config.hw_optb",
            "persist.sys.iaware_google_conn", "persist.sys.iaware.mngenhance",
        )
        val NAME = Regex("""\b[a-zA-Z][\w]*(\.[a-zA-Z_][\w]*){1,}(:[\w.]+)?""")
        val LINE_FACTS = listOf(
            "Is client connected", "connects=", "connectTime=", "Heartbeat", "heartbeat", "Reconnect", "lostConnection", "disconnectTime", "Fallback",
        )
        val LINE_EVENTS = listOf("Client HB", "Server HB", "Close err", "Connected", "Connecting", "doze", "Heartbeat", "HB_ALARM", "suspended")
        val HOURLY = Regex("""^\s*\d\d-\d\d \d\d:00 \|""")
    }
}
