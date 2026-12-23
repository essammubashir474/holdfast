package com.essam.holdfast.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.essam.holdfast.GuardState
import com.essam.holdfast.IGuard
import com.essam.holdfast.IGuardListener
import com.essam.holdfast.JournalLine
import com.essam.holdfast.guard.Grip
import com.essam.holdfast.guard.GuardService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One consistent look at the guard. */
class Snapshot(val guard: GuardState, val events: List<JournalLine>, val takenAt: Long)

/** The screen's line to the guard process. Connected only while the screen is visible. */
class GuardLink(private val context: Context) {
    private val flow = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = flow

    /** One thread: the guard answers in order, and the screen never waits for it. */
    private val worker = Executors.newSingleThreadExecutor()
    private val asked = AtomicBoolean()

    @Volatile
    private var guard: IGuard? = null

    /** What was asked while the guard was not there to hear it, right after a rotation for example. */
    private val unsaid = ArrayList<(IGuard) -> Unit>()

    private val listener = object : IGuardListener.Stub() {
        override fun onChanged() = refresh()
    }

    private val tie = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val early = synchronized(unsaid) {
                guard = IGuard.Stub.asInterface(binder)
                unsaid.toList().also { unsaid.clear() }
            }
            ask { it.listen(listener) }
            early.forEach(::ask)
            refresh()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            // The guard's process ended. Android restarts it and calls onServiceConnected again.
            guard = null
        }
    }

    fun connect() {
        GuardService.start(context, GuardService.ACTION_OPENED)
        context.bindService(Intent(context, GuardService::class.java), tie, Context.BIND_AUTO_CREATE)
    }

    fun disconnect() {
        guard?.let { g -> worker.execute { runCatching { g.unlisten(listener) } } }
        guard = null
        runCatching { context.unbindService(tie) }
    }

    fun refresh() {
        // Many changes in a row need only one fresh look.
        if (!asked.compareAndSet(false, true)) return
        worker.execute {
            asked.set(false)
            val g = guard ?: return@execute
            try {
                val now = System.currentTimeMillis()
                flow.value = Snapshot(g.state(), g.events("", now - WINDOW_MS, 1_000), now)
            } catch (e: Exception) {
                Log.w("Holdfast", "guard did not answer: $e")
            }
        }
    }

    fun keep(key: String, grip: Grip = Grip.FIRM) = ask { it.keep(key, grip.ordinal) }
    fun drop(key: String) = ask { it.drop(key) }
    fun lookNow() = ask { it.lookNow() }
    fun setReach(on: Boolean) = ask { it.setReach(on) }
    fun setNoDoze(on: Boolean) = ask { it.setNoDoze(on) }
    fun setAnchor(on: Boolean) = ask { it.setAnchor(on) }

    /** Delivers the path of the report on the worker thread, or an empty text. */
    fun report(onResult: (String) -> Unit) = ask { onResult(runCatching { it.report() }.getOrDefault("")) }

    /** Older history of one app, delivered on the worker thread. */
    fun history(key: String, onResult: (List<JournalLine>) -> Unit) = ask {
        onResult(it.events(key, 0, 300))
    }

    private fun ask(call: (IGuard) -> Unit) {
        val g = synchronized(unsaid) { guard.also { if (it == null) unsaid += call } } ?: return
        worker.execute { runCatching { call(g) } }
    }

    companion object {
        const val WINDOW_MS = 24 * 60 * 60_000L
    }
}
