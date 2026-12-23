package com.essam.holdfast.guard

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Process
import android.os.RemoteCallbackList
import android.os.SystemClock
import android.util.Log
import com.essam.holdfast.GuardState
import com.essam.holdfast.IGuard
import com.essam.holdfast.IGuardListener
import com.essam.holdfast.JournalLine
import com.essam.holdfast.R
import com.essam.holdfast.sys.OtherUser
import com.essam.holdfast.ui.MainActivity
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Keeps the guard running, in a process of its own that never loads the screens: the smaller it
 * is, the less reason the system has to remove it.
 */
class GuardService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var journal: Journal
    private lateinit var guard: Guard
    private lateinit var keeps: Keeps
    private val listeners = RemoteCallbackList<IGuardListener>()
    private var shownCount = -1

    private var inFront = false

    /** The owner has swiped our notification away. We need none to go on, so it stays away. */
    private var swiped = false

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart ?: return
            handler.post { guard.onPackageChanged(pkg) }
        }
    }

    private val stops = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart ?: return
            handler.post { guard.onForceStopped(pkg) }
        }
    }

    /** The moment someone picks up the phone is a good one to make sure that all is well. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.post {
                when (intent.action) {
                    Intent.ACTION_USER_PRESENT -> guard.onUnlocked()
                    Intent.ACTION_SCREEN_ON -> guard.onScreen(true)
                    Intent.ACTION_SCREEN_OFF -> guard.onScreen(false)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        thread = HandlerThread("guard", Process.THREAD_PRIORITY_MORE_FAVORABLE).also { it.start() }
        handler = SteadyHandler(thread.looper)
        journal = Journal(this)
        keeps = Keeps(this)
        guard = Guard(this, handler, keeps, Options(this), journal, ::changed, ::showStuck)
        handler.post {
            val before = lastEnd()
            noteStart(before)
            guard.start(before?.timestamp ?: 0)
        }
        registerReceiver(
            packages,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            },
        )
        registerReceiver(stops, IntentFilter(Intent.ACTION_PACKAGE_RESTARTED).apply { addDataScheme("package") })
        registerReceiver(
            screen,
            IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Said to the guard before this one, it does not count: this one has yet to come forward.
        if (intent?.action == ACTION_SWIPED && inFront) swiped = true
        // Android expects this promptly after every start, whatever comes next.
        goForeground(maxOf(0, shownCount))
        if (!hasWork(this)) {
            rest()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TICK -> handler.post { guard.tick() }
            ACTION_ALARM -> handler.post { guard.onAlarm() }
            ACTION_OPENED -> handler.post { guard.onOpened() }
            ACTION_AFRESH -> handler.post { guard.lookNow() }
        }
        // Null intent, sticky: the system itself brings us back after a kill.
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        unregisterReceiver(packages)
        unregisterReceiver(stops)
        unregisterReceiver(screen)
        handler.post {
            guard.stop()
            journal.close()
            thread.quitSafely()
        }
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // "Close all" was pressed. We stay, and look at once at who else was swept away.
        handler.post { guard.tick() }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val binder = object : IGuard.Stub() {
        override fun state(): GuardState = onGuard { guard.state(NotificationWatch.connected) }

        override fun keep(key: String, grip: Int) {
            handler.post { guard.keep(AppKey.parse(key), Grip.of(grip)) }
        }

        override fun drop(key: String) {
            handler.post { guard.drop(AppKey.parse(key)) }
        }

        override fun events(key: String, since: Long, limit: Int): List<JournalLine> = onGuard {
            journal.events(key, since, limit.coerceIn(1, 1_000)).map { e ->
                JournalLine().apply {
                    id = e.id; at = e.at; app = e.app; kind = e.kind.name
                    value = e.value; detail = e.detail; text = e.text
                }
            }
        }

        override fun listen(listener: IGuardListener) {
            listeners.register(listener)
        }

        override fun unlisten(listener: IGuardListener) {
            listeners.unregister(listener)
        }

        override fun lookNow() {
            handler.post { guard.lookNow() }
        }

        override fun setReach(on: Boolean) {
            handler.post { guard.setReach(on) }
        }

        override fun setNoDoze(on: Boolean) {
            handler.post { guard.setNoDoze(on) }
        }

        override fun setAnchor(on: Boolean) {
            handler.post { guard.setAnchor(on) }
        }

        override fun report(): String {
            val answer = CompletableFuture<File?>()
            handler.post { guard.report(NotificationWatch.connected) { answer.complete(it) } }
            return runCatching { answer.get(40, TimeUnit.SECONDS) }.getOrNull()?.path.orEmpty()
        }
    }

    /** Runs [block] on the guard's own thread and waits for the answer. */
    private fun <T> onGuard(block: () -> T): T {
        val task = FutureTask(Callable(block))
        handler.post(task)
        return task.get(5, TimeUnit.SECONDS)
    }

    /** With nothing to do there is no reason to run, let alone to show a notification. */
    private fun rest() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        shownCount = -1
        inFront = false
        swiped = false
        stopSelf()
    }

    private fun changed() {
        val up = guard.runningCount
        when {
            !hasWork(this) -> if (shownCount >= 0) rest()
            // The first app was just chosen: from now on the service lives by itself.
            shownCount < 0 -> start(this)
            up != shownCount -> goForeground(up)
        }
        synchronized(listeners) {
            val n = listeners.beginBroadcast()
            for (i in 0 until n) runCatching { listeners.getBroadcastItem(i).onChanged() }
            listeners.finishBroadcast()
        }
    }

    /** Delay of one notification; called by [NotificationWatch] from its own thread. */
    fun onMessage(pkg: String, userId: Int, delayMs: Long) {
        handler.post {
            val key = AppKey(pkg, userId)
            if (guard.isKept(key)) journal.add(Kind.DELAY, key.toString(), value = delayMs)
        }
    }

    /** How the guard before this one ended. Null when the phone was restarted since. */
    private fun lastEnd(): ApplicationExitInfo? = runCatching {
        val bootedAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(packageName, 0, 5)
            .firstOrNull { it.processName.endsWith(":guard") }?.takeIf { it.timestamp > bootedAt }
    }.getOrNull()

    /** How long we were gone ourselves, and why, is part of the honest picture. */
    private fun noteStart(before: ApplicationExitInfo?) {
        // Messages that came while we were gone are to be judged like all others.
        before?.let { NotificationWatch.countFrom(it.timestamp) }
        journal.add(
            Kind.GUARD_UP, "",
            value = before?.let { System.currentTimeMillis() - it.timestamp } ?: 0,
            detail = if (before != null) "RESTART" else "BOOT",
            text = before?.description.orEmpty(),
        )
    }

    /** Some phones refuse every way in. Then one tap by the owner is all it takes, if they know. */
    private fun showStuck(apps: List<AppKey>) {
        val manager = getSystemService(NotificationManager::class.java)
        if (apps.isEmpty()) {
            manager.cancel(STUCK_ID)
            return
        }
        manager.createNotificationChannel(
            NotificationChannel(STUCK, getString(R.string.channel_stuck), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val names = apps.map { key ->
            runCatching { packageManager.getApplicationInfo(key.pkg, 0).loadLabel(packageManager).toString() }.getOrDefault(key.pkg)
        }
        val one = apps.singleOrNull()?.takeIf { it.userId == OtherUser.MINE }
        val open = one?.let { packageManager.getLaunchIntentForPackage(it.pkg) } ?: Intent(this, MainActivity::class.java)
        val note = Notification.Builder(this, STUCK)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(resources.getQuantityString(R.plurals.stuck_title, apps.size, apps.size, names.first()))
            .setContentText(if (one != null) getString(R.string.stuck_text) else names.joinToString())
            .setContentIntent(
                PendingIntent.getActivity(this, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setGroup(STUCK)
            .build()
        manager.notify(STUCK_ID, note)
    }

    private fun goForeground(count: Int) {
        shownCount = count
        if (swiped) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_guard), NotificationManager.IMPORTANCE_MIN)
                    .apply { setShowBadge(false) },
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(resources.getQuantityString(R.plurals.note_holding, count, count))
            .setContentIntent(open)
            .setDeleteIntent(
                PendingIntent.getService(
                    this, 5, Intent(this, GuardService::class.java).setAction(ACTION_SWIPED), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setShowWhen(false)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTE_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTE_ID, note)
            }
            inFront = true
        } catch (e: Exception) {
            // Not allowed from here right now. The notification listener still keeps us running.
            Log.w(Guard.TAG, "no foreground: $e")
        }
    }

    companion object {
        /** Have a look, nothing special. */
        const val ACTION_TICK = "com.essam.holdfast.TICK"

        /** The same, from the alarm clock. */
        const val ACTION_ALARM = "com.essam.holdfast.ALARM"

        /** The owner looks at Holdfast. */
        const val ACTION_OPENED = "com.essam.holdfast.OPENED"

        /** Something about our own rights may have changed: try everything again. */
        const val ACTION_AFRESH = "com.essam.holdfast.AFRESH"

        /** Our notification was swiped away, which Android allows since version 14. */
        private const val ACTION_SWIPED = "com.essam.holdfast.SWIPED"
        const val CHANNEL = "guard"
        private const val NOTE_ID = 1
        private const val STUCK = "stuck"
        private const val STUCK_ID = 3

        /** Set while the service runs in this process. */
        @Volatile
        var instance: GuardService? = null
            private set

        /** Apps are chosen, and the owner of the phone has allowed us to look after them. */
        fun hasWork(context: Context): Boolean = !Keeps(context).isEmpty &&
            context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

        /** Safe to call from anywhere, any number of times. Does nothing while there is no work. */
        fun start(context: Context, action: String? = null) {
            if (!hasWork(context)) return
            val intent = Intent(context, GuardService::class.java).setAction(action)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(Guard.TAG, "cannot start in the background: $e")
            }
        }
    }
}

/** One step going wrong must not take the guard down with it. The next step gets its chance. */
private class SteadyHandler(looper: Looper) : Handler(looper) {
    override fun dispatchMessage(msg: Message) {
        try {
            super.dispatchMessage(msg)
        } catch (e: Exception) {
            Log.e(Guard.TAG, "a step of the guard failed", e)
        }
    }
}
