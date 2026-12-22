package com.essam.holdfast.guard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.util.Log
import com.essam.holdfast.sys.OtherUser

/**
 * Standing connections to the kept apps' account services.
 *
 * The second grip, independent of [Pins] and made of public Android calls only: an app that a
 * foreground service is connected to ranks as high as that service. It may use the network while
 * the phone sleeps, is not ended when the recent-apps list is cleared, and when something does end
 * it, Android itself starts it again to restore the connection.
 */
class Ties(
    private val context: Context,
    private val handler: Handler,
    /** A process at the other end has just ended. Android announces that to nobody else. */
    private val onLost: () -> Unit,
) {
    private inner class Tie(val key: AppKey, val service: String) : ServiceConnection {
        var isUp = false

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            handler.post { isUp = true }
        }

        /** The other process ended. The connection stays and Android restores it. */
        override fun onServiceDisconnected(name: ComponentName) {
            handler.post {
                isUp = false
                onLost()
            }
        }

        /** The app was updated or force-stopped: this connection will never come back by itself. */
        override fun onBindingDied(name: ComponentName) {
            handler.post {
                cut(this)
                onLost()
            }
        }

        /** Connected, but the service has nothing to talk with. The rank counts all the same. */
        override fun onNullBinding(name: ComponentName) {
            handler.post { isUp = true }
        }
    }

    private val ties = HashMap<AppKey, Tie>()

    fun isTied(key: AppKey): Boolean = ties[key]?.isUp == true

    /** Connects to [target] if it has a suitable service and is not connected yet. */
    fun ensure(target: Target) {
        val service = target.tie?.className
        val old = ties[target.key]
        if (old != null) {
            if (old.service == service) return
            cut(old)
        }
        if (service == null) return
        val tie = Tie(target.key, service)
        val intent = Intent(Waker.ACCOUNT_ACTIONS.first()).setComponent(ComponentName(target.key.pkg, service))
        val bound = runCatching {
            OtherUser.bindService(context, intent, tie, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT, target.key.userId)
        }.getOrElse {
            Log.w(Guard.TAG, "${target.key}: no connection: $it")
            false
        }
        // Also after a refusal: Android wants the connection object back.
        if (bound) ties[target.key] = tie else runCatching { context.unbindService(tie) }
    }

    fun release(key: AppKey) {
        ties[key]?.let(::cut)
    }

    fun releaseAll() = ties.values.toList().forEach(::cut)

    private fun cut(tie: Tie) {
        if (ties[tie.key] === tie) ties.remove(tie.key)
        runCatching { context.unbindService(tie) }
    }
}
