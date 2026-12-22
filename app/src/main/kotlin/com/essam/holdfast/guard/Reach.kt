package com.essam.holdfast.guard

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.essam.holdfast.core.ExitCause
import com.essam.holdfast.core.ExitReader
import com.essam.holdfast.core.ReachPolicy
import com.essam.holdfast.core.StoppedState
import com.essam.holdfast.core.WakeRoute
import com.essam.holdfast.sys.OtherUser
import com.essam.holdfast.sys.Sys
import java.util.concurrent.Executor

/**
 * Looks after the apps that are not kept, in one respect only: when the phone has silenced one of
 * them (see [ReachPolicy]), it is started once, out of sight. From then on it is on its own again,
 * and messages reach it as on any other phone.
 *
 * Runs on the guard's thread; the slow part happens on [aside].
 */
class Reach(
    private val context: Context,
    private val handler: Handler,
    private val aside: Executor,
    private val waker: Waker,
    private val journal: Journal,
    private val options: Options,
    private val isKept: (AppKey) -> Boolean,
    private val stayAwake: () -> Unit,
    private val onChange: () -> Unit,
) {
    private class Silent(val key: AppKey, val cause: ExitCause) {
        var routes: List<WakeRoute>? = null
        var next = 0
    }

    private val packages = context.packageManager
    private val policy = ReachPolicy()
    private val waiting = LinkedHashMap<AppKey, Silent>()
    private val shut = LinkedHashSet<AppKey>()
    private var sweptAt = NEVER
    private var busy = false

    var isOn = false
        private set

    /** Silenced apps with no quiet way in. Only opening them helps, and that may have happened. */
    fun unreachable(): List<String> {
        shut.removeAll { !isStopped(it) }
        return shut.map { it.toString() }
    }

    fun set(on: Boolean) {
        if (isOn == on) return
        isOn = on
        waiting.clear()
        shut.clear()
        sweptAt = NEVER
        handler.removeCallbacks(step)
        busy = false
        if (on) sweep()
    }

    /** [pkg] was just force-stopped, by a person ([byHand]) or by the phone. */
    fun onStopped(pkg: String, byHand: Boolean) {
        if (byHand) options.noteHandStop(pkg)
        if (!isOn || byHand) return
        // Its last words are written down a moment after its end.
        handler.postDelayed({ aside.execute { examine(listOf(pkg), usedSince()) } }, WORDS_MS)
    }

    /** Looks for apps that were silenced while nobody watched. */
    fun sweepIfDue() {
        if (isOn && (sweptAt == NEVER || SystemClock.elapsedRealtime() - sweptAt > SWEEP_MS)) sweep()
    }

    private fun sweep() {
        sweptAt = SystemClock.elapsedRealtime()
        aside.execute {
            val used = usedSince()
            val stopped = runCatching { packages.getInstalledApplications(0) }.getOrDefault(emptyList())
                .filter { it.isStopped }.map { it.packageName }
            examine(stopped, used)
            handler.post { if (shut.removeAll { it.pkg !in stopped }) onChange() }
        }
    }

    // ---- aside: is it silent, and does somebody want it so? ----

    /** Packages opened lately, with the time of the last use. */
    private fun usedSince(): Map<String, Long> = runCatching {
        val now = System.currentTimeMillis()
        val since = now - ReachPolicy.USED_WITHIN_MS
        context.getSystemService(UsageStatsManager::class.java).queryAndAggregateUsageStats(since, now)
            .mapValues { it.value.lastTimeUsed }.filterValues { it >= since }
    }.getOrDefault(emptyMap())

    private fun examine(pkgs: List<String>, used: Map<String, Long>) {
        val silent = pkgs.mapNotNull { pkg ->
            val usedAt = used[pkg]
            if (usedAt == null || pkg == context.packageName) return@mapNotNull null
            // Stopped by its owner since it was last opened.
            if (options.handStopOf(pkg) > usedAt) return@mapNotNull null
            val state = Sys.dump("package", pkg)?.let { StoppedState.parse(it, MY_USER) }
            if (state == null || !state.stopped || state.neverOpened) return@mapNotNull null
            val end = runCatching { Sys.lastExit(pkg, 0, MY_USER) }.getOrNull()
            val cause = end?.let { ExitReader.classify(it.reason, it.description) }
            if (ReachPolicy.isWanted(state.by, cause, end?.timestamp ?: 0, usedAt)) return@mapNotNull null
            Silent(AppKey(pkg, MY_USER), cause ?: ExitCause.UNKNOWN)
        }
        if (silent.isNotEmpty()) handler.post { silent.forEach(::add) }
    }

    // ---- on the guard's thread: one after the other, for after "close all" there may be many ----

    private fun add(app: Silent) {
        if (!isOn || isKept(app.key) || app.key in waiting) return
        val wait = policy.waitFor(app.key.toString(), SystemClock.elapsedRealtime())
        if (wait > 0) {
            Log.i(Guard.TAG, "${app.key} is silenced again and again, resting for ${wait / 60_000} min")
            handler.postDelayed({ aside.execute { examine(listOf(app.key.pkg), usedSince()) } }, wait)
            return
        }
        waiting[app.key] = app
        if (!busy) {
            busy = true
            handler.postDelayed(step, FIRST_MS)
        }
        stayAwake()
    }

    private val step = Runnable { proceed() }

    private fun proceed() {
        val app = waiting.values.firstOrNull()
        if (app == null) {
            busy = false
            return
        }
        stayAwake()
        val done = when {
            isKept(app.key) -> true
            // Meanwhile opened by its owner, or by the nudge of the last round.
            !isStopped(app.key) -> {
                if (app.next > 0) onFreed(app)
                true
            }
            else -> !nudge(app)
        }
        if (done) waiting.remove(app.key)
        handler.postDelayed(step, if (done) 0 else CHECK_MS)
    }

    /** Tries the next way in. False when there is none left. */
    private fun nudge(app: Silent): Boolean {
        val routes = app.routes ?: waker.inspect(app.key)?.routes.orEmpty().take(MAX_WAYS).also { app.routes = it }
        val route = routes.getOrNull(app.next++)
        if (route == null) {
            if (shut.add(app.key)) onChange()
            Log.i(Guard.TAG, "${app.key} is silenced and cannot be reached")
            return false
        }
        waker.nudge(app.key, route)
        return true
    }

    private fun onFreed(app: Silent) {
        policy.onWoken(app.key.toString(), SystemClock.elapsedRealtime(), app.cause)
        shut.remove(app.key)
        journal.add(Kind.FREED, app.key.toString(), detail = app.cause.name)
        Log.i(Guard.TAG, "${app.key} was silenced (${app.cause}) and can be reached again")
        onChange()
    }

    private fun isStopped(key: AppKey): Boolean =
        runCatching { packages.getApplicationInfo(key.pkg, 0).isStopped }.getOrDefault(false)

    private val ApplicationInfo.isStopped get() = flags and ApplicationInfo.FLAG_STOPPED != 0

    private companion object {
        val MY_USER = OtherUser.MINE
        const val NEVER = Long.MIN_VALUE
        const val WORDS_MS = 1_500L
        const val FIRST_MS = 1_500L
        const val CHECK_MS = 1_200L
        const val MAX_WAYS = 4
        const val SWEEP_MS = 2 * 60 * 60_000L
    }
}
