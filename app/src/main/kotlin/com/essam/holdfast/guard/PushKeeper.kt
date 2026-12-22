package com.essam.holdfast.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.SystemClock
import android.util.Log

/**
 * Looks after the one connection over which Google delivers messages to nearly every app.
 *
 * Play services checks it itself, but on mobile data only every quarter of an hour, and after a few
 * failures it may wait hours before it tries again. That is fine on a phone that leaves it alone.
 * Here it gets a gentle tap whenever the connection may just have died.
 */
class PushKeeper(
    private val context: Context,
    private val handler: Handler,
    /** Wi-Fi was left for mobile data, or the other way round. */
    private val onNetwork: () -> Unit,
    /** The process that holds the connection has ended. */
    private val onLost: () -> Unit,
) {
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private var running = false
    private var bound = false
    private var checkedAt = NEVER
    private val later = Runnable { check("as promised") }

    /** On mobile data the operator may drop a silent connection without telling anybody. */
    var onMobileData = false
        private set

    /**
     * A standing connection to the service where apps register for messages. It is open to every
     * app and lives in the same process as the message line, which it lifts to our own rank.
     */
    private val tie = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
        override fun onNullBinding(name: ComponentName) = Unit

        override fun onServiceDisconnected(name: ComponentName) {
            handler.post { onLost() }
        }

        /** Play services was updated or switched off. If this one try fails, the next check tries again. */
        override fun onBindingDied(name: ComponentName) {
            handler.post {
                untie()
                onLost()
                handler.postDelayed({ if (running) tie() }, 10_000)
            }
        }
    }

    private val watch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // The new network needs a moment before a connection over it can succeed.
            handler.postDelayed({ check("new network") }, 3_000)
        }

        override fun onCapabilitiesChanged(network: Network, now: NetworkCapabilities) =
            setMobile(now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))

        override fun onLost(network: Network) = setMobile(false)
    }

    private fun setMobile(yes: Boolean) {
        if (yes == onMobileData) return
        onMobileData = yes
        onNetwork()
    }

    fun start() {
        if (running) return
        running = true
        tie()
        runCatching { networks.registerDefaultNetworkCallback(watch, handler) }
        check("start")
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(later)
        untie()
        runCatching { networks.unregisterNetworkCallback(watch) }
        onMobileData = false
    }

    /**
     * Asks Play services to prove that the connection works, and to restore it if it does not.
     * It ignores more than one such request per minute, so one that comes too early waits.
     */
    fun check(why: String) {
        if (!running) return
        if (!bound) tie()
        val now = SystemClock.elapsedRealtime()
        handler.removeCallbacks(later)
        if (checkedAt != NEVER && now - checkedAt < PAUSE_MS) {
            handler.postDelayed(later, checkedAt + PAUSE_MS - now)
            return
        }
        checkedAt = now
        val ask = Intent(HEARTBEAT).setPackage(PLAY_SERVICES).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        runCatching { context.sendBroadcast(ask) }
        Log.i(Guard.TAG, "message line checked: $why")
    }

    private fun tie() {
        if (bound) return
        val intent = Intent(REGISTER).setPackage(PLAY_SERVICES)
        bound = runCatching {
            context.bindService(intent, tie, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        }.getOrDefault(false)
        if (!bound) runCatching { context.unbindService(tie) }
    }

    private fun untie() {
        if (bound) runCatching { context.unbindService(tie) }
        bound = false
    }

    private companion object {
        const val PLAY_SERVICES = "com.google.android.gms"
        const val HEARTBEAT = "com.google.android.intent.action.MCS_HEARTBEAT"
        const val REGISTER = "com.google.android.c2dm.intent.REGISTER"
        const val PAUSE_MS = 65_000L
        const val NEVER = Long.MIN_VALUE
    }
}
