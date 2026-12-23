package com.essam.holdfast.guard

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.essam.holdfast.AppState
import com.essam.holdfast.GuardState
import com.essam.holdfast.core.Delays
import com.essam.holdfast.core.ExitCause
import com.essam.holdfast.core.ExitReader
import com.essam.holdfast.core.LruParser
import com.essam.holdfast.core.Plan
import com.essam.holdfast.core.Proc
import com.essam.holdfast.core.PushLine
import com.essam.holdfast.core.RevivePolicy
import com.essam.holdfast.setup.SetupScript
import com.essam.holdfast.sys.OtherUser
import com.essam.holdfast.sys.Sys
import com.essam.holdfast.sys.UidEvents
import java.util.concurrent.Executors

/**
 * Watches the kept apps, pins their processes, and brings them back when something ends them.
 *
 * Runs on one thread ([handler]); everything here must be called on it unless noted otherwise.
 */
class Guard(
    private val context: Context,
    private val handler: Handler,
    private val keeps: Keeps,
    private val options: Options,
    private val journal: Journal,
    private val onChange: () -> Unit,
    /** The kept apps that nothing brings back. Only their owner can open them. */
    private val onStuck: (List<AppKey>) -> Unit,
) {
    private inner class Kept(val key: AppKey, var grip: Grip) {
        var target: Target? = null
        val policy = RevivePolicy()
        var alive = false
        var held = false
        var frozen = false
        var processes = 0
        var mainPid = 0
        var everSeen = false

        var goneAt = 0L
        var goneWall = 0L
        var backAt = 0L

        /** Its end was noticed, but the reason is not written down yet. */
        var recording = false
        var lastCause: ExitCause? = null
        var wokenWall = 0L
        var left: Plan.Leave? = null

        var route = 0
        var nudgedAt = 0L

        /** Wake-ups in a row that had no effect. */
        var failures = 0
        val isStuck: Boolean get() = !alive && left == null && target != null && failures >= STUCK_AFTER

        /** When the next wake-up is due, on the clock that keeps running in deep sleep. */
        var wakeDue = NEVER
        val wake = Runnable { nudge(this) }
        val check = Runnable { checkNudge(this) }

        fun owns(p: Proc): Boolean {
            val t = target ?: return false
            return p.ownerUid == t.uid && !p.isIsolated && (p.name in t.processes || p.name.startsWith(key.pkg))
        }
    }

    private val apps = LinkedHashMap<AppKey, Kept>()
    /** For things that take a while. An app waiting to be woken must not wait for them. */
    private val aside = Executors.newSingleThreadExecutor()
    private val pins = Pins(aside)
    private val ties = Ties(context, handler, onLost = { lookSoon(EVENT_SETTLE_MS) })
    private val waker = Waker(context, handler)
    private val events = UidEvents { uid, what -> handler.post { onUid(uid, what) } }
    private val push = PushKeeper(context, handler, onNetwork = ::armWatchdog, onLost = { lookSoon(EVENT_SETTLE_MS) })
    private val reach = Reach(
        context, handler, aside, waker, journal, options,
        isKept = apps::containsKey, stayAwake = { stayAwake(WAKE_LOCK_MS) }, onChange = onChange,
    )
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val wakeLock = powerManager
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "holdfast:wake").apply { setReferenceCounted(false) }

    private var watched: Set<Int> = emptySet()
    private val playServicesUid: Int? by lazy {
        runCatching { context.packageManager.getPackageUid(PLAY_SERVICES, 0) }.getOrNull()
    }
    private var canLook = false

    /** The question "is it frozen?" was added in an update of Android 16. */
    private var canSeeFrost = true
    private var blindLooks = 0
    /** The app on the screen, empty while there is none. */
    private var topApp = ""
    private var carrier = 0
    private val forceStopped = LinkedHashSet<String>()
    private var line: PushLine? = null
    private var lineReadAt = 0L
    private val startedAt = System.currentTimeMillis()
    private val upSince = SystemClock.elapsedRealtime()

    /** When the guard before this one ended, if the phone has not been restarted since; else 0. */
    private var blindSince = 0L
    private val scan = Runnable { look() }
    private var scanAt = Long.MAX_VALUE
    private var settle = 0
    private var stuck: List<AppKey> = emptyList()
    private var alarmDue = 0L
    private var alarmIn = 0L
    private val alarms = ArrayDeque<Report.Late>()

    fun start(blindSince: Long) {
        this.blindSince = blindSince
        keeps.all().forEach { (key, grip) -> apps[key] = Kept(key, grip) }
        refreshTargets()
        options.renew()
        proveNoDoze()
        attend()
        look()
        armWatchdog()
        handler.postDelayed(rounds, ROUND_MS)
    }

    /** Everything that depends on which apps are kept, and on whether we may do anything for them. */
    private fun attend() {
        watch()
        val list = apps.keys.toList()
        aside.execute { SetupScript.writeKept(context, list) }
        val work = GuardService.hasWork(context)
        if (work) push.start() else push.stop()
        reach.set(options.reach && work)
    }

    /**
     * Android tells us about processes of our own user only, and about an app only when its last
     * process ends. So for apps in the work profile, for apps that run several processes, and when
     * it tells us nothing at all, somebody has to walk the rounds. This clock stops while the phone
     * is asleep, so it wakes nobody up.
     */
    private val rounds = object : Runnable {
        override fun run() {
            if (watched.isEmpty() || apps.values.any { it.key.userId != MY_USER || it.processes > 1 }) {
                if (apps.isNotEmpty()) look()
            }
            handler.postDelayed(this, ROUND_MS)
        }
    }

    fun stop() {
        if (watched.isNotEmpty()) Sys.unwatchUids(events)
        watched = emptySet()
        handler.removeCallbacksAndMessages(null)
        pins.releaseAll()
        ties.releaseAll()
        push.stop()
        waker.close()
        if (wakeLock.isHeld) wakeLock.release()
        aside.shutdown()
    }

    // ---- what the user asks for ----

    fun keep(key: AppKey, grip: Grip) {
        keeps.put(key, grip)
        val app = apps.getOrPut(key) { Kept(key, grip) }
        app.grip = grip
        app.target = waker.inspect(key)
        attend()
        look()
    }

    fun drop(key: AppKey) {
        keeps.remove(key)
        options.setLeft(key, false)
        ties.release(key)
        apps.remove(key)?.let {
            cancelWake(it)
            handler.removeCallbacks(it.check)
        }
        attend()
        look()
    }

    fun setReach(on: Boolean) {
        options.reach = on
        attend()
        onChange()
    }

    fun setNoDoze(on: Boolean) {
        options.setNoDoze(on)
        proveNoDoze()
        onChange()
    }

    /** A switch that is on and does nothing would be a lie. */
    private fun proveNoDoze() {
        if (options.noDoze) handler.postDelayed({ if (options.dropNoDozeIfIgnored()) onChange() }, DOZE_PROOF_MS)
    }

    fun setAnchor(on: Boolean) {
        options.setAnchor(on)
        onChange()
    }

    /** Our own rights may have changed: whatever could not be done before gets another try. */
    fun lookNow() {
        refreshTargets()
        options.renew()
        attend()
        look()
        tryAgain(forgive = true)
    }

    /** The owner looks at Holdfast. That is no moment to be waiting for the next try. */
    fun onOpened() {
        tick()
        tryAgain(forgive = true)
    }

    /** The phone was unlocked. */
    fun onUnlocked() {
        tick()
        tryAgain(forgive = false)
    }

    private fun tryAgain(forgive: Boolean) {
        for (app in apps.values) {
            if (app.alive || app.left != null) continue
            // Waiting because it did not last is one thing, waiting because it did not start another.
            if (app.wakeDue != NEVER && app.failures == 0) continue
            if (forgive) app.policy.forgiveMisses()
            wakeIn(app, FIRST_WAKE_MS)
        }
    }

    /** An app was installed, updated or removed. */
    fun onPackageChanged(pkg: String) {
        val changed = apps.values.filter { it.key.pkg == pkg }
        if (changed.isEmpty()) return
        changed.forEach { it.target = waker.inspect(it.key) }
        // Installed anew, it has a new uid.
        watch()
        lookSoon(500)
    }

    /** The alarm went off. Some phones let it come when it suits them, so that is worth a note. */
    fun onAlarm() {
        val now = SystemClock.elapsedRealtime()
        if (alarmDue != 0L) {
            alarms += Report.Late(System.currentTimeMillis(), alarmIn, now - alarmDue)
            if (alarms.size > 200) alarms.removeFirst()
        }
        tick()
    }

    /** Regular check, for whatever the events may have missed. */
    fun tick() {
        stayAwake(TICK_MS)
        armWatchdog()
        for (app in apps.values) {
            // Looked at while its user space was locked, an app seems to have no way in.
            if (app.target?.routes.isNullOrEmpty()) app.target = waker.inspect(app.key)
        }
        watch()
        look()
        push.check("regular")
        reach.sweepIfDue()
        journal.trim()
        if (SystemClock.elapsedRealtime() - upSince > LISTENER_MS) NotificationWatch.repair(context)
        if (!powerManager.isInteractive) lookForFrost()
    }

    fun onScreen(on: Boolean) {
        // Some phones cut connections when the screen goes off, after a little while.
        if (on) push.check("screen on") else handler.postDelayed({ push.check("screen off") }, AFTER_SCREEN_MS)
    }

    /** The system announces every force-stop, whoever asked for it. */
    fun onForceStopped(pkg: String) {
        forceStopped += pkg
        lookSoon(EVENT_SETTLE_MS)
    }

    private fun armWatchdog() {
        alarmIn = if (push.onMobileData) MOBILE_TICK_MS else Watchdog.PERIOD_MS
        alarmDue = SystemClock.elapsedRealtime() + alarmIn
        Watchdog.arm(context, alarmIn)
    }

    /** Hands [then] a file about what this phone does to its apps, on another thread. */
    fun report(listening: Boolean, then: (java.io.File?) -> Unit) {
        val state = state(listening)
        val events = journal.events("", System.currentTimeMillis() - 3 * DAY_MS, 1_500)
        val late = alarms.toList()
        aside.execute {
            then(runCatching { Report(context).write(state, events, late) }.onFailure { Log.w(TAG, "no report: $it") }.getOrNull())
        }
    }

    private fun stayAwake(ms: Long) {
        // A new, shorter time would replace a longer one that still runs.
        if (ms >= WAKE_LOCK_MS || !wakeLock.isHeld) wakeLock.acquire(ms)
    }

    fun isKept(key: AppKey): Boolean = apps.containsKey(key)

    private fun refreshTargets() = apps.values.forEach { it.target = waker.inspect(it.key) }

    // ---- watching ----

    /** Subscribes to the kept apps, again whenever the set of them has changed. */
    private fun watch() {
        val uids = if (GuardService.hasWork(context)) {
            apps.values.filter { it.key.userId == MY_USER }.mapNotNullTo(HashSet()) { it.target?.uid }
        } else {
            HashSet()
        }
        if (uids.isNotEmpty()) playServicesUid?.let(uids::add)
        if (uids == watched) return
        if (watched.isNotEmpty()) Sys.unwatchUids(events)
        watched = emptySet()
        if (uids.isEmpty()) return
        try {
            Sys.watchUids(events, context.packageName, uids.toIntArray())
            watched = uids
        } catch (e: Throwable) {
            Log.w(TAG, "cannot watch processes: $e")
        }
    }

    private fun onUid(uid: Int, what: UidEvents.What) {
        if (uid !in watched) return
        // The phone may be about to fall asleep, and a dead app does not call twice.
        if (what == UidEvents.What.GONE) stayAwake(TICK_MS)
        lookSoon(EVENT_SETTLE_MS)
    }

    private fun lookSoon(delay: Long) {
        val at = SystemClock.uptimeMillis() + delay
        if (at >= scanAt) return
        handler.removeCallbacks(scan)
        scanAt = at
        handler.postAtTime(scan, at)
    }

    private fun look() {
        handler.removeCallbacks(scan)
        scanAt = Long.MAX_VALUE
        val procs = Sys.dump("activity", "lru")?.let(LruParser::parse).orEmpty()
        canLook = procs.isNotEmpty()
        if (!canLook) {
            // The system was too busy to answer, or somebody took a right away from us. An app that
            // has just ended will not announce itself again, so somebody has to ask again.
            if (GuardService.hasWork(context)) {
                if (blindLooks < 3) stayAwake(WAKE_LOCK_MS)
                lookSoon(BLIND_MS[minOf(blindLooks++, BLIND_MS.size - 1)])
            }
            onChange()
            return
        }
        blindLooks = 0
        topApp = procs.firstOrNull { it.state == "TOP" }?.name.orEmpty()
        if (forceStopped.isNotEmpty()) {
            val byHand = topApp in SETTINGS_APPS
            forceStopped.filter { AppKey(it, MY_USER) !in apps }.forEach { reach.onStopped(it, byHand) }
            forceStopped.clear()
        }
        procs.firstOrNull { it.name == "$PLAY_SERVICES.persistent" }?.let {
            // A new process means a new connection. See that it gets one.
            if (carrier != 0 && carrier != it.pid) handler.postDelayed({ push.check("Play services restarted") }, 5_000)
            carrier = it.pid
        }

        val wanted = HashSet<Int>()
        var newborn = false
        var loose = false
        // Whatever we hold is of no use while the messages do not reach the phone.
        if (apps.isNotEmpty()) procs.filter(::carriesMessages).forEach {
            pins.ensure(it)
            wanted += it.pid
        }
        for (app in apps.values) {
            // While the work profile has a break, its apps may run on. That is nothing to hold on to.
            val mine = if (OtherUser.isUp(context, app.key.userId)) procs.filter(app::owns) else emptyList()
            app.processes = mine.size
            if (app.grip.pins) mine.forEach {
                if (!pins.has(it.pid)) newborn = true
                if (!it.rank.isHeld) loose = true
                pins.ensure(it)
                wanted += it.pid
            }
            app.held = mine.isNotEmpty() && mine.all { it.rank.isHeld }
            val main = mine.firstOrNull { it.name == app.target?.mainProcess }
            // Only to an app that runs: connecting would start one that the user has stopped.
            if (!app.grip.pins) ties.release(app.key) else if (main != null) app.target?.let(ties::ensure)
            update(app, main)
        }
        pins.keepOnly(wanted)

        // A pin set on a process that is still starting is wiped when it reports for duty. So a
        // fresh process is looked at a few more times, until the system shows it as held.
        if (newborn) settle = 0
        if (loose && pins.trouble == null && settle < SETTLE_MS.size) lookSoon(SETTLE_MS[settle++])

        // Delayed work stands still while the phone is in deep sleep, real time does not.
        val now = SystemClock.elapsedRealtime()
        apps.values.filter { !it.alive && it.wakeDue <= now }.forEach(::nudge)
        reportStuck()
        onChange()
    }

    /**
     * The process in which Google Play services holds the connection for push messages. Honor's
     * battery manager was seen putting it on its delay list like any other app.
     */
    private fun carriesMessages(p: Proc): Boolean =
        !p.isIsolated && (p.name == PLAY_SERVICES || p.name == "$PLAY_SERVICES.persistent")

    private fun update(app: Kept, main: Proc?) {
        val was = app.alive
        val oldPid = app.mainPid
        app.alive = main != null
        when {
            main != null -> {
                app.mainPid = main.pid
                app.everSeen = true
                if (!was) onBack(app) else if (oldPid != main.pid) onSwapped(app, oldPid)
            }
            was -> onGone(app, oldPid)
            !app.everSeen -> onFirstMissed(app)
        }
    }

    /** Not running when we started, or just chosen: bring it up once. */
    private fun onFirstMissed(app: Kept) {
        app.everSeen = true
        if (options.isLeft(app.key)) {
            app.left = Plan.Leave(Plan.Why.USER_STOPPED_IT)
            return
        }
        // Whatever swept the guard away may have taken this app along.
        if (blindSince != 0L) runCatching {
            val end = Sys.lastExit(app.key.pkg, 0, app.key.userId)
            if (end != null && end.processName == app.target?.mainProcess && end.timestamp >= blindSince - 2_000) {
                app.goneWall = end.timestamp
                app.goneAt = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - end.timestamp)
                val cause = ExitReader.classify(end.reason, end.description)
                app.lastCause = cause
                journal.add(Kind.GONE, app.key.toString(), detail = cause.name, text = end.description.orEmpty(), at = end.timestamp)
            }
        }
        // One after the other, for there may be many. And after a restart of the phone everybody
        // wants to start at once: then we can wait a little.
        val rush = SystemClock.elapsedRealtime() < RUSH_MS
        val before = apps.values.count { it.wakeDue != NEVER }
        wakeIn(app, if (rush) 5_000L + 1_500L * before else FIRST_WAKE_MS + 400L * before)
    }

    private fun wakeIn(app: Kept, delayMs: Long) {
        handler.removeCallbacks(app.wake)
        app.wakeDue = SystemClock.elapsedRealtime() + delayMs
        handler.postDelayed(app.wake, delayMs)
    }

    private fun cancelWake(app: Kept) {
        handler.removeCallbacks(app.wake)
        app.wakeDue = NEVER
    }

    // ---- an app went away ----

    private fun onGone(app: Kept, pid: Int) {
        app.goneAt = SystemClock.elapsedRealtime()
        app.goneWall = System.currentTimeMillis()
        app.mainPid = 0
        app.frozen = false
        app.recording = true
        val stoppedBy = topApp
        // Without this the phone may fall asleep between the kill and the wake-up.
        stayAwake(WAKE_LOCK_MS)
        // The system writes down the reason a moment after the process is gone.
        handler.postDelayed({
            app.recording = false
            if (apps[app.key] !== app) return@postDelayed
            val cause = record(app, pid)
            if (app.alive) {
                noteReturn(app)
                return@postDelayed
            }
            val plan = app.policy.onGone(cause, app.goneAt, stoppedBy in SETTINGS_APPS)
            // An app that is only to be brought back may rest when the phone needs the room, unless
            // it was silenced: then no message would reach it all the while.
            val rests = !app.grip.pins && cause in SHORT_OF_MEMORY && plan is Plan.Wake && !isSilenced(app.key)
            follow(app, if (rests) Plan.Wake(REST_MS) else plan)
        }, REASON_MS)
    }

    /** Ended and back between two looks: still an end, and worth knowing about. */
    private fun onSwapped(app: Kept, oldPid: Int) {
        val now = SystemClock.elapsedRealtime()
        app.goneAt = now
        app.goneWall = System.currentTimeMillis()
        app.backAt = now
        app.policy.onBack(now)
        record(app, oldPid)
        noteReturn(app)
    }

    private fun isSilenced(key: AppKey): Boolean = key.userId == MY_USER && runCatching {
        context.packageManager.getApplicationInfo(key.pkg, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
    }.getOrDefault(false)

    private fun record(app: Kept, pid: Int): ExitCause {
        var text = ""
        var cause = ExitCause.UNKNOWN
        runCatching {
            Sys.lastExit(app.key.pkg, pid, app.key.userId)?.let {
                text = it.description.orEmpty()
                cause = ExitReader.classify(it.reason, it.description)
            }
        }
        app.lastCause = cause
        journal.add(Kind.GONE, app.key.toString(), detail = cause.name, text = text, at = app.goneWall)
        Log.i(TAG, "${app.key} gone: $cause ($text)")
        return cause
    }

    private fun follow(app: Kept, plan: Plan) {
        when (plan) {
            is Plan.Wake -> {
                app.left = null
                // While we are connected, Android restarts the app after a second, whatever we plan.
                if (plan.delayMs > TIED_WAIT_MS) ties.release(app.key)
                wakeIn(app, plan.delayMs)
            }
            is Plan.Leave -> {
                app.left = plan
                ties.release(app.key)
                if (plan.why == Plan.Why.USER_STOPPED_IT) options.setLeft(app.key, true)
                journal.add(Kind.LEFT, app.key.toString(), detail = plan.why.name)
                cancelWake(app)
                if (plan.untilMs != Long.MAX_VALUE) {
                    wakeIn(app, maxOf(0, plan.untilMs - SystemClock.elapsedRealtime()))
                }
                onChange()
            }
        }
    }

    private fun nudge(app: Kept) {
        cancelWake(app)
        if (app.alive || apps[app.key] !== app) return
        if (!OtherUser.isUp(context, app.key.userId)) {
            // Its work profile is switched off or still locked. Nothing runs there, as intended.
            app.left = Plan.Leave(Plan.Why.PROFILE_OFF)
            wakeIn(app, ROUND_MS)
            onChange()
            return
        }
        app.left = null
        if (app.target?.routes.isNullOrEmpty()) app.target = waker.inspect(app.key)
        val routes = app.target?.routes.orEmpty()
        if (routes.isEmpty()) {
            app.failures = STUCK_AFTER
            wakeIn(app, NO_WAY_MS)
            reportStuck()
            onChange()
            return
        }
        // Once it has turned out to be hopeless, a short look is enough.
        stayAwake(if (app.failures < STUCK_AFTER) WAKE_LOCK_MS else 2 * WAKE_CHECK_MS)
        app.nudgedAt = SystemClock.elapsedRealtime()
        val route = routes[app.route % routes.size]
        val sent = waker.nudge(app.key, route)
        Log.i(TAG, "${app.key} nudged through ${route.door.className}: sent=$sent")
        handler.removeCallbacks(app.check)
        handler.postDelayed(app.check, if (sent) WAKE_CHECK_MS else 50)
    }

    private fun checkNudge(app: Kept) {
        if (apps[app.key] !== app) return
        look()
        if (app.alive) return
        // Try the next way in, a little later.
        app.route++
        app.failures++
        journal.add(Kind.WAKE_FAILED, app.key.toString(), value = app.route.toLong())
        follow(app, app.policy.onWakeFailed())
        reportStuck()
    }

    private fun onBack(app: Kept) {
        cancelWake(app)
        handler.removeCallbacks(app.check)
        app.backAt = SystemClock.elapsedRealtime()
        app.policy.onBack(app.backAt)
        app.left = null
        app.failures = 0
        options.setLeft(app.key, false)
        // Its end first, if that is still to be written down.
        if (!app.recording) noteReturn(app)
    }

    private fun noteReturn(app: Kept) {
        val away = if (app.goneAt == 0L) 0 else maxOf(1, app.backAt - app.goneAt)
        // A slow start is still our doing. Hours after the last try it is somebody else's.
        if (app.nudgedAt != 0L && app.backAt - app.nudgedAt < OURS_MS) {
            app.wokenWall = System.currentTimeMillis()
            journal.add(Kind.WOKEN, app.key.toString(), value = away)
            Log.i(TAG, "${app.key} is back after $away ms")
        } else if (away > 0) {
            journal.add(Kind.BACK, app.key.toString(), value = away)
        }
        app.nudgedAt = 0
        app.goneAt = 0
    }

    private fun reportStuck() {
        val now = apps.values.filter { it.isStuck }.map { it.key }
        if (now == stuck) return
        stuck = now
        onStuck(now)
    }

    /**
     * Some phones stop processes in their tracks with a freezer of their own, and Android's lists
     * know nothing of it. The kernel does.
     */
    private fun lookForFrost() {
        if (!canSeeFrost) return
        for (app in apps.values.filter { it.alive && it.mainPid != 0 }) {
            val pid = app.mainPid
            aside.execute {
                val answer = Sys.cmd("activity", "isfrozen", "$pid").orEmpty()
                handler.post {
                    if (NO_SUCH_COMMAND in answer) canSeeFrost = false
                    // Anything else, such as an error, tells us nothing.
                    if (app.mainPid == pid && ("true" in answer || "false" in answer)) onFrost(app, "true" in answer)
                }
            }
        }
    }

    private fun onFrost(app: Kept, frozen: Boolean) {
        val was = app.frozen
        app.frozen = frozen
        if (!frozen) return
        if (!was) {
            journal.add(Kind.FROZEN, app.key.toString())
            Log.i(TAG, "${app.key} is frozen by the phone")
        }
        // To let a call through, the phone has to thaw it, at least for a moment.
        app.target?.routes?.firstOrNull()?.let { waker.nudge(app.key, it) }
        onChange()
    }

    // ---- what the screen shows ----

    /**
     * Reading the line takes Play services some work and can take seconds, so it happens at most
     * once a minute and never on this thread: an app waiting to be woken must not wait for it.
     */
    private fun refreshLine() {
        val now = SystemClock.elapsedRealtime()
        if (!canLook || (lineReadAt != 0L && now - lineReadAt < LINE_AGE_MS)) return
        // Better nothing for a moment than what was true yesterday.
        if (now - lineReadAt > 5 * LINE_AGE_MS) line = null
        lineReadAt = now
        aside.execute {
            val fresh = Sys.dump("activity", "service", "$PLAY_SERVICES/.gcm.GcmService")?.let(PushLine::parse)
            handler.post {
                line = fresh
                onChange()
            }
        }
    }

    val runningCount: Int get() = apps.values.count { it.alive }

    fun state(listening: Boolean): GuardState = GuardState().also { s ->
        refreshLine()
        s.runningSince = startedAt
        s.canLook = canLook
        s.canPin = canLook && pins.trouble == null
        s.canWatch = watched.isNotEmpty()
        s.trouble = pins.trouble.orEmpty()
        s.listening = listening
        val line = line
        s.line = if (line == null) 0 else if (line.connected) 2 else 1
        s.lineUpForMs = line?.upForMs ?: -1
        s.lineDrops = line?.dropsToday ?: -1
        s.lineDelayed = line?.delayedToday ?: -1
        s.reach = options.reach
        s.silenced = reach.unreachable()
        s.noDoze = options.noDoze
        s.canNoDoze = options.canNoDoze
        s.canSeeFrost = canSeeFrost
        s.anchor = options.anchor
        val dayAgo = System.currentTimeMillis() - DAY_MS
        s.apps = apps.values.map { it.toState(dayAgo) }
    }

    private fun Kept.toState(since: Long) = AppState().also { s ->
        val name = key.toString()
        s.key = name
        s.grip = grip.ordinal
        s.installed = target != null
        s.alive = alive
        s.held = held
        s.tied = ties.isTied(key)
        s.frozen = frozen
        s.processes = processes
        s.routes = target?.routes?.size ?: 0
        s.exempt = powerManager.isIgnoringBatteryOptimizations(key.pkg)
        s.stuck = isStuck
        s.wakeInMs = if (alive || wakeDue == NEVER) -1 else maxOf(0, wakeDue - SystemClock.elapsedRealtime())
        s.lastGoneAt = goneWall
        s.lastCause = lastCause?.name.orEmpty()
        s.lastWokenAt = wokenWall
        s.goneToday = journal.count(Kind.GONE, name, since)
        s.wokenToday = journal.count(Kind.WOKEN, name, since)
        s.left = left?.why?.name.orEmpty()
        val delays = Delays.summarise(journal.values(Kind.DELAY, name, since))
        s.messagesToday = delays?.count ?: 0
        s.lateToday = delays?.late ?: 0
        s.medianDelayMs = delays?.medianMs ?: -1
    }

    companion object {
        const val TAG = "Holdfast"
        private const val NEVER = Long.MAX_VALUE
        private const val PLAY_SERVICES = "com.google.android.gms"
        private const val NO_SUCH_COMMAND = "Unknown command"
        private val MY_USER = OtherUser.MINE

        private const val EVENT_SETTLE_MS = 40L
        private const val REASON_MS = 120L
        private const val FIRST_WAKE_MS = 1_500L
        private const val RUSH_MS = 3 * 60_000L
        private const val WAKE_CHECK_MS = 2_500L

        /** Every way in was tried by then, some of them twice, over about a minute. */
        private const val STUCK_AFTER = 5
        private const val NO_WAY_MS = 10 * 60_000L
        private const val OURS_MS = 30_000L

        /** Shorter waits than this are over before Android restores a connection. */
        private const val TIED_WAIT_MS = 1_000L
        private val SETTLE_MS = longArrayOf(150, 300, 700, 1_500, 4_000)
        private val BLIND_MS = longArrayOf(1_000, 2_000, 5_000, 15_000, 60_000)
        private const val ROUND_MS = 20_000L
        private const val REST_MS = 10 * 60_000L
        private const val LINE_AGE_MS = 60_000L
        private const val WAKE_LOCK_MS = 20_000L
        private const val TICK_MS = 3_000L
        private const val AFTER_SCREEN_MS = 30_000L
        private const val LISTENER_MS = 60_000L

        /** By then the system has read a changed setting. */
        private const val DOZE_PROOF_MS = 1_500L

        /**
         * Mobile networks forget a silent connection, some within minutes, and tell nobody. Play
         * services itself looks after it only every 14 minutes there. On Wi-Fi it adapts.
         */
        private const val MOBILE_TICK_MS = 5 * 60_000L
        private const val DAY_MS = 24 * 60 * 60_000L

        private val SHORT_OF_MEMORY = setOf(ExitCause.TIDY_UP, ExitCause.LOW_MEMORY, ExitCause.VENDOR_MEMORY)

        /** Where a person presses "Force stop". Anything else that force-stops is not the user. */
        private val SETTINGS_APPS = setOf("com.android.settings")
    }
}
