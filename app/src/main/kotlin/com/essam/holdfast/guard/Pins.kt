package com.essam.holdfast.guard

import android.os.Build
import android.os.IBinder
import android.util.Log
import com.essam.holdfast.core.Proc
import com.essam.holdfast.sys.Phone
import com.essam.holdfast.sys.Sys
import java.util.concurrent.Executor

/**
 * Keeps the system from freezing or dropping processes, by pid.
 *
 * The system ties such a request to a token and forgets it when the token's owner dies. The token
 * used here belongs to the system itself, so a pin holds even while the guard is being restarted.
 * It ends with the process it protects, or through [release].
 *
 * Android 17's first update removes the call behind this. That is why it is not the only grip, see
 * [Ties], and why [trouble] is shown to the user instead of being swallowed.
 */
class Pins(private val aside: Executor) {
    private val pins = HashMap<Int, String>()
    private val thawed = HashMap<Int, String>()
    private val token: IBinder? by lazy { Sys.service("activity") }

    /** Why pinning does not work here, or null while it does. */
    var trouble: String? = null
        private set

    fun has(pid: Int): Boolean = pins.containsKey(pid)

    /** Pins [proc], or renews a pin that the system no longer shows. */
    fun ensure(proc: Proc) {
        if (pins[proc.pid] == proc.name && proc.rank.isHeld) return
        try {
            pin(token ?: return, proc.pid)
            pins[proc.pid] = proc.name
            trouble = null
        } catch (e: Throwable) {
            // SecurityException: the permission is not granted (yet).
            // IllegalStateException, UnsupportedOperationException: this Android has retired the call.
            trouble = "${e.javaClass.simpleName}: ${e.message}"
            // Second best: it keeps its low rank, but Android at least never freezes it. Not where the
            // maker has a freezer of its own: that one could not let go of the process any more.
            if (!Phone.isStrict && Build.VERSION.SDK_INT >= 35 && thawed[proc.pid] != proc.name) {
                thawed[proc.pid] = proc.name
                aside.execute { Sys.cmd("activity", "unfreeze", "--sticky", "${proc.pid}") }
            }
        }
    }

    /**
     * The system sets the pin first and then updates its books, all of it in our name. When the
     * process holds a wake lock that was suspended because of its low rank, the battery statistics
     * want a right that only the system has. That error comes back to us although the pin is set,
     * and it cuts the update short. The next call completes it: by then the wake lock counts again,
     * and nothing is left to write down. Seen on Android 15; the code is the same from 14 to 16.
     */
    private fun pin(token: IBinder, pid: Int) {
        repeat(BOOKS) {
            try {
                return Sys.setProcessImportant(token, pid, true)
            } catch (e: SecurityException) {
                if (NEEDED in e.message.orEmpty()) throw e
                Log.i(Guard.TAG, "pinning $pid worked, but Android stumbled over its own books: ${e.message}")
            }
        }
    }

    fun release(pid: Int) {
        if (pins.remove(pid) == null) return
        runCatching { Sys.setProcessImportant(token ?: return, pid, false) }
    }

    /** Forgets processes that no longer exist or are no longer wanted. */
    fun keepOnly(wanted: Set<Int>) {
        pins.keys.filter { it !in wanted }.forEach(::release)
        thawed.keys.retainAll(wanted)
    }

    fun releaseAll() = pins.keys.toList().forEach(::release)

    private companion object {
        /** Without this one the system refuses the pin itself, and says so. */
        const val NEEDED = "SET_PROCESS_LIMIT"

        /** One error per suspended wake lock. More than a few in one app are not to be expected. */
        const val BOOKS = 5
    }
}
