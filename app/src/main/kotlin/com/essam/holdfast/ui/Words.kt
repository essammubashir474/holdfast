package com.essam.holdfast.ui

import android.content.res.Resources
import com.essam.holdfast.AppState
import com.essam.holdfast.JournalLine
import com.essam.holdfast.R
import com.essam.holdfast.core.ExitCause
import com.essam.holdfast.core.Plan
import com.essam.holdfast.guard.Grip
import com.essam.holdfast.guard.Kind
import java.text.NumberFormat

/** Turns what the guard reports into sentences. */
object Words {
    fun duration(res: Resources, ms: Long): String = when {
        ms < 10_000 -> {
            val seconds = NumberFormat.getNumberInstance(res.configuration.locales[0]).apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }.format(maxOf(100L, ms) / 1000.0)
            res.getString(R.string.time_ms, seconds)
        }
        ms < 90_000 -> res.getString(R.string.time_s, ms / 1000)
        ms < 90 * 60_000L -> res.getString(R.string.time_min, ms / 60_000)
        else -> res.getString(R.string.time_h, (ms + 1_800_000) / 3_600_000)
    }

    /** A bare number, in the digits the rest of the text uses. */
    fun count(res: Resources, n: Int): String = NumberFormat.getIntegerInstance(res.configuration.locales[0]).format(n)

    fun state(res: Resources, app: AppState, withCount: Boolean = true): String {
        val firm = Grip.of(app.grip).pins
        return when {
            !app.installed -> res.getString(R.string.state_missing)
            app.alive && app.frozen -> res.getString(R.string.state_frozen)
            app.alive && firm && !app.held -> res.getString(R.string.state_loose)
            app.alive && app.goneToday > 0 && withCount -> res.getQuantityString(
                if (firm) R.plurals.state_held_closed else R.plurals.state_running_closed, app.goneToday, app.goneToday,
            )
            app.alive -> res.getString(if (firm) R.string.state_held else R.string.state_running)
            app.left == Plan.Why.USER_STOPPED_IT.name -> res.getString(R.string.state_user_stopped)
            app.left == Plan.Why.KEEPS_CRASHING.name -> res.getString(R.string.state_crashing)
            app.left == Plan.Why.PROFILE_OFF.name -> res.getString(R.string.state_profile_off)
            app.routes == 0 || app.stuck -> res.getString(R.string.state_no_route)
            app.wakeInMs > SOON_MS -> res.getString(R.string.state_waiting_until, duration(res, app.wakeInMs))
            else -> res.getString(R.string.state_returning)
        }
    }

    /** True when the state above is something the user should look at. */
    fun isTrouble(app: AppState): Boolean =
        !app.installed || app.frozen || (!app.alive && app.left != Plan.Why.PROFILE_OFF.name)

    private const val SOON_MS = 15_000L

    fun cause(res: Resources, name: String): String {
        val cause = ExitCause.entries.firstOrNull { it.name == name } ?: ExitCause.UNKNOWN
        return res.getString(
            when (cause) {
                ExitCause.RECENTS -> R.string.cause_recents
                ExitCause.FORCE_STOP -> R.string.cause_force_stop
                ExitCause.VENDOR_MEMORY -> R.string.cause_vendor_memory
                ExitCause.VENDOR_POWER -> R.string.cause_vendor_power
                ExitCause.VENDOR_CLEAN -> R.string.cause_vendor_clean
                ExitCause.LOW_MEMORY -> R.string.cause_low_memory
                ExitCause.TIDY_UP -> R.string.cause_tidy_up
                ExitCause.RESTRICTED -> R.string.cause_restricted
                ExitCause.CRASH -> R.string.cause_crash
                ExitCause.NOT_RESPONDING -> R.string.cause_not_responding
                ExitCause.EXITED -> R.string.cause_exited
                ExitCause.APP_CHANGED -> R.string.cause_app_changed
                ExitCause.OTHER, ExitCause.UNKNOWN -> R.string.cause_other
            },
        )
    }
}

/** An app was gone from [from] until [until]; null means it still is. */
class Gap(val from: Long, val until: Long?)

/** One line of the history: a closing together with what followed. */
class Happening(val at: Long, val text: String, val note: String?, val isGood: Boolean)

object History {
    /** [events] newest first, as the guard delivers them. */
    fun gaps(events: List<JournalLine>, app: AppState): List<Gap> = gaps(events, app.key, app.alive)

    private fun gaps(events: List<JournalLine>, app: String, isUp: Boolean): List<Gap> {
        val out = ArrayList<Gap>()
        var open: Long? = null
        for (e in events.asReversed()) {
            if (e.app != app) continue
            when (e.kind) {
                Kind.GONE.name -> {
                    open?.let { out += Gap(it, e.at) }
                    open = e.at
                }
                Kind.WOKEN.name, Kind.BACK.name -> {
                    // Written down a moment after its end was: the duration is the exact part.
                    open?.let { out += Gap(it, minOf(e.at, it + maxOf(1, e.value))) }
                    open = null
                }
            }
        }
        // An app that runs is not gone, even if nobody saw it come back.
        open?.let { if (!isUp) out += Gap(it, null) }
        return out
    }

    fun happenings(res: Resources, events: List<JournalLine>): List<Happening> {
        val out = ArrayList<Happening>()
        // Newest first: a return is met before the closing it belongs to.
        var back: JournalLine? = null
        for (e in events) when (e.kind) {
            Kind.WOKEN.name, Kind.BACK.name -> {
                if (e.value == 0L) {
                    out += Happening(e.at, res.getString(R.string.event_brought_up), null, isGood = true)
                } else {
                    back = e
                }
            }
            Kind.GONE.name -> {
                val note = back?.let { res.getString(R.string.event_back_after, Words.duration(res, it.value)) }
                out += Happening(e.at, Words.cause(res, e.detail), note, isGood = back != null)
                back = null
            }
            Kind.FROZEN.name -> out += Happening(e.at, res.getString(R.string.event_frozen), null, isGood = false)
            Kind.LEFT.name -> out += Happening(
                e.at,
                res.getString(
                    if (e.detail == Plan.Why.USER_STOPPED_IT.name) R.string.event_left_user else R.string.event_left_crash,
                ),
                null, isGood = false,
            )
        }
        return out
    }

    /** Typical time until an app was back, or null when nothing had to be brought back. */
    fun typicalReturn(events: List<JournalLine>, app: String? = null): Long? = events
        .filter { it.kind == Kind.WOKEN.name && it.value > 0 && (app == null || it.app == app) }
        .map { it.value }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
}
