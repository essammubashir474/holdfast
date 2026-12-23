package com.essam.holdfast.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.essam.holdfast.R
import com.essam.holdfast.guard.Guard
import com.essam.holdfast.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Asks for the pairing code in a notification. It has to be one: the phone shows the code in its
 * own settings, and forgets it as soon as that page is left.
 */
class PairingService : Service() {
    private lateinit var wireless: Wireless
    private val scope: CoroutineScope = MainScope()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_pairing), NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) },
        )
        wireless = Wireless(applicationContext)
        wireless.start()
        show(wireless.state.value)
        scope.launch {
            wireless.state.collect { state ->
                shared.value = state
                show(state)
                // Trying again starts from the beginning. That takes a fresh service.
                if (state == Wireless.State.Done || state == Wireless.State.Failed(Wireless.Why.REFUSED)) {
                    delay(4_000)
                    stopSelf()
                }
            }
        }
        // Nobody is coming any more.
        scope.launch {
            delay(PATIENCE_MS)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CODE -> RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)
                ?.let { wireless.onCode(it.toString()) }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        // Since Android 14 it can be swiped away, but there is no other place for the code. And the
        // same mistake made twice wants to be answered twice.
        show(wireless.state.value, quietly = intent?.action == ACTION_SWIPED)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wireless.stop()
        scope.cancel()
        val last = shared.value
        if (last != Wireless.State.Done && last != Wireless.State.Failed(Wireless.Why.REFUSED)) shared.value = Wireless.State.Off
        super.onDestroy()
    }

    private fun show(state: Wireless.State, quietly: Boolean = false) {
        val (title, text) = when (state) {
            Wireless.State.Off, Wireless.State.Waiting -> R.string.pairing_waiting_title to R.string.pairing_waiting_text
            Wireless.State.CodeWanted -> R.string.pairing_code_title to R.string.pairing_code_text
            Wireless.State.Working -> R.string.pairing_working_title to R.string.pairing_working_text
            Wireless.State.Done -> R.string.setup_done_title to R.string.pairing_done_text
            is Wireless.State.Failed -> R.string.pairing_failed_title to textOf(state.why)
        }
        val wantsCode = state == Wireless.State.CodeWanted || state is Wireless.State.Failed
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(getString(title))
            .setContentText(getString(text))
            .setStyle(Notification.BigTextStyle().bigText(getString(text)))
            .setOngoing(state != Wireless.State.Done)
            // Pops up once, when the code is wanted; everything else stays quiet.
            .setOnlyAlertOnce(state != Wireless.State.CodeWanted)
            // Leaving the page with the digits makes them worthless, so a tap must not lead away.
            .setContentIntent(open.takeUnless { state == Wireless.State.CodeWanted })
            // On its own, so that the button is not folded away with other notifications.
            .setGroup(CHANNEL)
            // Left to a summary that does not exist, the alert is not given at all.
            .setGroupAlertBehavior(if (quietly) Notification.GROUP_ALERT_SUMMARY else Notification.GROUP_ALERT_ALL)
        if (wantsCode) {
            note.addAction(codeAction())
                // Swiped away, the place for the code comes back at once. The others are only news.
                .setDeleteIntent(command(4, ACTION_SWIPED))
                // In colour it goes to the top of the list, above any chat. Further down it would be
                // folded up, and the button with it.
                .setColorized(true).setColor(getColor(R.color.icon_ground))
        }
        if (state != Wireless.State.Done) note.addAction(stopAction())
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTE_ID, note.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTE_ID, note.build())
            }
        } catch (e: Exception) {
            Log.w(Guard.TAG, "pairing service in the background: $e")
        }
    }

    private fun textOf(why: Wireless.Why) = when (why) {
        Wireless.Why.WRONG_CODE -> R.string.pairing_wrong_code
        Wireless.Why.NO_CONNECTION -> R.string.pairing_no_connection
        Wireless.Why.REFUSED -> R.string.pairing_refused
    }

    private fun codeAction(): Notification.Action {
        val input = RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.pairing_code_hint)).build()
        // Mutable, because the system writes the answer into it.
        val reply = PendingIntent.getForegroundService(
            this, 2, Intent(this, PairingService::class.java).setAction(ACTION_CODE),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_check), getString(R.string.pairing_enter), reply,
        ).addRemoteInput(input).build()
    }

    private fun stopAction(): Notification.Action {
        return Notification.Action.Builder(null, getString(R.string.cancel), command(3, ACTION_STOP)).build()
    }

    private fun command(id: Int, action: String) = PendingIntent.getService(
        this, id, Intent(this, PairingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "pairing"
        private const val NOTE_ID = 2
        private const val KEY_CODE = "code"
        private const val ACTION_CODE = "code"
        private const val ACTION_STOP = "stop"
        private const val ACTION_SWIPED = "swiped"
        private const val PATIENCE_MS = 10 * 60_000L

        private val shared = MutableStateFlow<Wireless.State>(Wireless.State.Off)

        /** For the setup page, which lives in the same process. */
        val state: StateFlow<Wireless.State> = shared

        fun start(context: Context) {
            if (shared.value !in listOf(Wireless.State.Waiting, Wireless.State.CodeWanted, Wireless.State.Working)) {
                shared.value = if (LocalAdb(context).isPaired) Wireless.State.Working else Wireless.State.Waiting
            }
            context.startForegroundService(Intent(context, PairingService::class.java))
        }
    }
}
