package com.essam.holdfast.sys

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/**
 * The few system calls Holdfast makes that are not part of Android's public API.
 *
 * Every one of them is guarded by a permission that only the owner of the phone can hand out,
 * once, over adb. Nothing here works around a permission check.
 */
object Sys {
    /**
     * Unlocks reflection on hidden members. Needed in every process that uses this object, and
     * only once: newer versions of Android warn about a second time and mean to refuse it.
     */
    fun unlock() = unlocked

    private val unlocked: Unit by lazy {
        if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("L")
    }

    private val getService: Method by lazy {
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
    }

    fun service(name: String): IBinder? = getService.invoke(null, name) as IBinder?

    /** The live `IActivityManager`. */
    private val activityManager: Any by lazy {
        ActivityManager::class.java.getDeclaredMethod("getService").apply { isAccessible = true }.invoke(null)!!
    }

    private fun method(name: String, parameters: Int): Method =
        Class.forName("android.app.IActivityManager").methods.first {
            it.name == name && it.parameterTypes.size == parameters
        }

    private val setProcessImportant by lazy { method("setProcessImportant", 4) }
    private val registerUidObserver by lazy { method("registerUidObserver", 4) }
    private val unregisterUidObserver by lazy { method("unregisterUidObserver", 1) }

    /** Exists since Android 14. */
    private val registerUidObserverForUids by lazy { runCatching { method("registerUidObserverForUids", 5) }.getOrNull() }

    /**
     * Tells the system that [pid] matters, for as long as [token] lives. The process moves to
     * "perceptible": it is not frozen, not idled, and not among the ones dropped to free memory.
     *
     * Needs SET_PROCESS_LIMIT.
     */
    fun setProcessImportant(token: IBinder, pid: Int, important: Boolean) {
        call<Any?> { setProcessImportant.invoke(activityManager, token, pid, important, "holdfast") }
    }

    /**
     * Reports what happens to the processes of [uids]. Older versions can only report on every app
     * there is, so the receiver has to pick out its own. Needs PACKAGE_USAGE_STATS.
     */
    fun watchUids(events: UidEvents, packageName: String, uids: IntArray) {
        // Below TRANSIENT_BACKGROUND an app is protected by its own weight; crossing that line in
        // either direction is when a pin has to be looked at.
        val line = PROCESS_STATE_TRANSIENT_BACKGROUND
        call<Any?> {
            registerUidObserverForUids?.invoke(
                activityManager, events.asInterface(), UidEvents.WANTED, line, packageName, uids,
            ) ?: registerUidObserver.invoke(activityManager, events.asInterface(), UidEvents.WANTED, line, packageName)
        }
    }

    /** Called getProviderMimeTypeAsync before Android 14. */
    private val askProviderType by lazy {
        runCatching { method("getMimeTypeFilterAsync", 3) }.getOrElse { method("getProviderMimeTypeAsync", 3) }
    }

    /** An answer nobody waits for. */
    private val ignoreAnswer: Any by lazy {
        val listener = Class.forName("android.os.RemoteCallback\$OnResultListener")
        val silent = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "Holdfast.ignoreAnswer"
                else -> null
            }
        }
        Class.forName("android.os.RemoteCallback").getConstructor(listener).newInstance(silent)
    }

    /**
     * Asks the system which type of data the provider [authority] has. Any app may ask that about
     * any provider. To find out, the system starts the provider's app, in its own name, and lifts
     * the "stopped" mark. The answer does not matter here.
     *
     * Waits until the app is up, or for 20 seconds. For another user, INTERACT_ACROSS_USERS is needed.
     */
    fun startByProvider(authority: String, userId: Int) {
        call<Any?> { askProviderType.invoke(activityManager, Uri.parse("content://$authority"), userId, ignoreAnswer) }
    }

    fun unwatchUids(events: UidEvents) {
        runCatching { call { unregisterUidObserver.invoke(activityManager, events.asInterface()) } }
    }

    private const val PROCESS_STATE_TRANSIENT_BACKGROUND = 8

    private val getExitReasons by lazy { method("getHistoricalProcessExitReasons", 4) }

    /**
     * How process [pid] of [pkg] ended, or its last one for 0. The public call does the same, but
     * only for users in whose space Holdfast itself is installed.
     */
    fun lastExit(pkg: String, pid: Int, userId: Int): ApplicationExitInfo? = exits(pkg, pid, userId, 1).firstOrNull()

    fun exits(pkg: String, pid: Int, userId: Int, limit: Int): List<ApplicationExitInfo> {
        val slice = call { getExitReasons.invoke(activityManager, pkg, pid, limit, userId) } ?: return emptyList()
        return (slice.javaClass.getMethod("getList").invoke(slice) as List<*>).filterIsInstance<ApplicationExitInfo>()
    }

    /** Unwraps reflection's wrapper so callers see the real SecurityException. */
    private inline fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: InvocationTargetException) {
        throw e.targetException ?: e
    }

    /**
     * What `dumpsys <service> <args>` prints, or null when the service did not answer in time.
     * Needs DUMP, and for some services PACKAGE_USAGE_STATS as well.
     */
    fun dump(service: String, vararg args: String, timeoutMs: Long = 4_000): String? {
        val binder = service(service) ?: return null
        val (read, write) = ParcelFileDescriptor.createPipe()
        return read.use {
            try {
                write.use { binder.dumpAsync(it.fileDescriptor, args) }
                readAll(read, SystemClock.elapsedRealtime() + timeoutMs)
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * Runs `cmd <args>` with this app's own rights and returns what it prints, or null when it
     * could not be run or took too long. Costs a process, so nothing for every day.
     */
    fun cmd(vararg args: String, timeoutMs: Long = 3_000): String? = runCatching {
        val process = ProcessBuilder("/system/bin/cmd", *args).redirectErrorStream(true).start()
        // The answers asked for here are a line or two and fit into the pipe.
        if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.inputStream.bufferedReader().readText().trim()
        } else {
            process.destroyForcibly()
            null
        }
    }.getOrNull()

    private fun readAll(from: ParcelFileDescriptor, deadline: Long): String? {
        val out = ByteArrayOutputStream(64 * 1024)
        val buffer = ByteArray(16 * 1024)
        val poll = StructPollfd().apply {
            fd = from.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        while (true) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            if (Os.poll(arrayOf(poll), left.toInt()) == 0) return null
            val n = Os.read(from.fileDescriptor, buffer, 0, buffer.size)
            if (n <= 0) return out.toString(Charsets.UTF_8.name())
            out.write(buffer, 0, n)
        }
    }
}
