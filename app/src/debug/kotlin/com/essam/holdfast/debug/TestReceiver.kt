package com.essam.holdfast.debug

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.essam.holdfast.IGuard
import com.essam.holdfast.guard.GuardService
import com.essam.holdfast.guard.Journal
import com.essam.holdfast.guard.Kind
import kotlin.concurrent.thread

/**
 * Lets the test scripts drive the guard:
 *
 *     am broadcast -n com.essam.holdfast/.debug.TestReceiver -a keep --es key com.example --ei grip 0
 *     am broadcast -n com.essam.holdfast/.debug.TestReceiver -a state
 */
class TestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        val tie = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val self = this
                thread {
                    pending.resultData = runCatching { answer(app, IGuard.Stub.asInterface(binder), intent) }
                        .getOrElse { "ERROR $it" }
                    pending.finish()
                    app.unbindService(self)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        app.bindService(Intent(app, GuardService::class.java), tie, Context.BIND_AUTO_CREATE)
    }

    private fun answer(context: Context, guard: IGuard, intent: Intent): String {
        val key = intent.getStringExtra("key").orEmpty()
        return when (intent.action) {
            "keep" -> { guard.keep(key, intent.getIntExtra("grip", 0)); "ok" }
            "drop" -> { guard.drop(key); "ok" }
            "look" -> { guard.lookNow(); "ok" }
            "reach" -> { guard.setReach(intent.getIntExtra("on", 1) == 1); "ok" }
            "anchor" -> { guard.setAnchor(intent.getIntExtra("on", 1) == 1); "ok" }
            "nodoze" -> { guard.setNoDoze(intent.getIntExtra("on", 1) == 1); "ok" }
            "state" -> guard.state().run {
                "look=$canLook pin=$canPin watch=$canWatch listening=$listening trouble=[$trouble]" +
                    " reach=$reach silenced=[${silenced.joinToString(",")}] nodoze=$noDoze candoze=$canNoDoze" +
                    " canfrost=$canSeeFrost anchor=$anchor line=$line" +
                    apps.joinToString("") {
                        " | ${it.key} alive=${it.alive} held=${it.held} tied=${it.tied} procs=${it.processes} routes=${it.routes}" +
                            " exempt=${it.exempt} stuck=${it.stuck} frozen=${it.frozen} wakein=${it.wakeInMs}" +
                            " gone=${it.goneToday} woken=${it.wokenToday} last=${it.lastCause} left=${it.left}" +
                            " messages=${it.messagesToday}"
                    }
            }
            "journal" -> guard.events(key, 0, intent.getIntExtra("limit", 20))
                .joinToString(" | ") { "${it.kind} ${it.app} ${it.value} ${it.detail} ${it.text} #${it.id}" }
            // Counted on the screens, but never listed one by one.
            "delays" -> Journal(context).run { values(Kind.DELAY, key, 0).joinToString(" ").also { close() } }
            "report" -> guard.report().let { "$it ${java.io.File(it).length()} bytes: " + java.io.File(it).readText().take(200_000) }
            else -> "?"
        }
    }
}
