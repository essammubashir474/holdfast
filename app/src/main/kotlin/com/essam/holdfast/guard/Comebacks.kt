package com.essam.holdfast.guard

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.essam.holdfast.core.Delays

/*
 * Ways for the guard itself to come back. They are independent of each other on purpose: a phone
 * that blocks one of them rarely blocks them all. Only the first one works after a force-stop.
 *
 *  - the system keeps the notification listener bound, and rebinds it after a kill
 *  - the service is sticky
 *  - an alarm looks after it every quarter of an hour, also while the phone dozes
 *  - a stored job does the same through another part of the system
 *  - start-up and app-update broadcasts
 */

/** Held by the system for as long as notification access is granted. */
class NotificationWatch : NotificationListenerService() {
    /**
     * Android may refuse to start the guard from the background. It never refuses a binding from
     * a service it holds itself, so the guard hangs on this one as well.
     */
    private val tie = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }
    private var tied = false

    /** Time of the newest message seen in each notification. Apps post the same one again and again. */
    private val seen = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Long>) = size > 300
    }

    override fun onCreate() {
        super.onCreate()
        tied = bindService(Intent(this, GuardService::class.java), tie, Context.BIND_AUTO_CREATE)
        GuardService.start(this)
    }

    override fun onDestroy() {
        connected = false
        if (tied) unbindService(tie)
        super.onDestroy()
    }

    override fun onListenerConnected() {
        connected = true
        GuardService.start(this)
    }

    override fun onListenerDisconnected() {
        connected = false
        requestRebind(ComponentName(this, NotificationWatch::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Ongoing entries (music, downloads, calls) are not messages.
        if (sbn.isOngoing || sbn.packageName == packageName) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        // Only the two times are used. The content is not looked at.
        val sent = sentAt(sbn.notification, sbn.postTime)
        // Sent before that: it may have been waiting for the phone to be switched on.
        if (sent < countedFrom || (seen.put(sbn.key, sent) ?: 0) >= sent) return
        val delay = Delays.of(sent, sbn.postTime) ?: return
        GuardService.instance?.onMessage(sbn.packageName, sbn.user.hashCode(), delay)
    }

    /**
     * Chat apps give every message its time. For the others, the time on the notification has to do.
     * So it does for messages with a login code in them: since Android 15 we are handed a blank one
     * in their place, which carries the moment it was handed to us.
     */
    private fun sentAt(note: Notification, postedAt: Long): Long {
        @Suppress("DEPRECATION")
        val messages = note.extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        val newest = Notification.MessagingStyle.Message.getMessagesFromBundleArray(messages).maxOfOrNull { it.timestamp }
        return if (newest == null || newest >= postedAt) note.`when` else newest
    }

    companion object {
        @Volatile
        var connected = false
            private set
        private var repairedAt = 0L

        @Volatile
        private var countedFrom = System.currentTimeMillis()

        /** Messages sent since then are measured. */
        fun countFrom(time: Long) {
            countedFrom = time
        }

        /**
         * Access is granted, and yet the system does not connect to us. That happens after an
         * update or a force-stop, and lasts until the next restart of the phone. Switching the
         * component off and on makes the system look again.
         */
        fun repair(context: Context) {
            val me = ComponentName(context, NotificationWatch::class.java)
            val now = SystemClock.elapsedRealtime()
            if (connected || (repairedAt != 0L && now - repairedAt < REPAIR_MS)) return
            if (!context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(me)) return
            repairedAt = now
            Log.i(Guard.TAG, "the system forgot to connect the notification listener, reminding it")
            for (state in intArrayOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)) {
                context.packageManager.setComponentEnabledSetting(me, state, PackageManager.DONT_KILL_APP)
            }
        }

        private const val REPAIR_MS = 60 * 60_000L
    }
}

/** Starts the guard after a restart of the phone, an update of this app, and the setup. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Watchdog.arm(context)
        GuardService.start(context, GuardService.ACTION_AFRESH)
    }
}

/** The regular look. Each one arranges for the next, and the guard shortens the wait if it has to. */
class Watchdog : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The next one first, so that the chain survives whatever happens below.
        arm(context)
        GuardService.start(context, GuardService.ACTION_ALARM)
    }

    companion object {
        const val PERIOD_MS = 15 * 60_000L

        fun arm(context: Context, inMs: Long = PERIOD_MS) {
            val next = PendingIntent.getBroadcast(
                context, 0, Intent(context, Watchdog::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val alarms = context.getSystemService(AlarmManager::class.java)
            if (!GuardService.hasWork(context)) {
                alarms.cancel(next)
                GuardJob.cancel(context)
                return
            }
            val at = SystemClock.elapsedRealtime() + inMs
            try {
                // Allowed for apps that are exempt from battery saving. The setup sees to that.
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, next)
            } catch (e: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, next)
            }
            GuardJob.arm(context)
        }
    }
}

class GuardJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        GuardService.start(this, GuardService.ACTION_TICK)
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val ID = 7

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)

        fun arm(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(ID) != null) return
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, GuardJob::class.java))
                    .setPeriodic(30 * 60_000L)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
