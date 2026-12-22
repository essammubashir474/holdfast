package com.essam.holdfast.guard

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.IBinder
import android.util.Log
import com.essam.holdfast.core.Door
import com.essam.holdfast.core.WakeRoute
import com.essam.holdfast.core.WakeRoutes
import com.essam.holdfast.sys.OtherUser
import com.essam.holdfast.sys.Sys
import java.util.concurrent.Executors

/** An installed app as the guard needs to know it. */
class Target(
    val key: AppKey,
    val uid: Int,
    val mainProcess: String,
    val processes: Set<String>,
    val routes: List<WakeRoute>,
    /** A service to stay connected to, if the app has a suitable one. */
    val tie: Door?,
)

/** An app in one user space. The work profile's copy of an app is a different app. */
data class AppKey(val pkg: String, val userId: Int = 0) {
    override fun toString(): String = if (userId == 0) pkg else "$pkg@$userId"

    companion object {
        fun parse(text: String): AppKey {
            val at = text.lastIndexOf('@')
            val user = if (at > 0) text.substring(at + 1).toIntOrNull() else null
            return if (user != null) AppKey(text.substring(0, at), user) else AppKey(text)
        }
    }
}

/** Finds and uses the quiet ways into other apps. */
class Waker(private val context: Context, private val handler: Handler) {
    private val myUser = OtherUser.MINE

    /** One app that does not come up must not hold up the others. */
    private val callers = Executors.newCachedThreadPool()

    fun isInstalled(key: AppKey): Boolean = packageInfo(key, 0) != null

    /** Null when the app is not installed (any more). */
    fun inspect(key: AppKey): Target? {
        val doors = PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_SERVICES
        val info = packageInfo(key, doors or PackageManager.GET_ACTIVITIES)
            // The answer for a giant of an app may not fit through. Its screens matter least.
            ?: packageInfo(key, doors) ?: return null
        val app = info.applicationInfo ?: return null
        val main = app.processName ?: key.pkg
        val processes = HashSet<String>().apply {
            add(main)
            info.activities?.forEach { add(it.processName) }
            info.services?.forEach { add(it.processName) }
            info.receivers?.forEach { add(it.processName) }
            info.providers?.forEach { add(it.processName) }
        }
        val all = doors(key, info)
        // Asked every time: the permission can arrive while we are running, through the setup.
        val held = heldPermissions()
        return Target(
            key, app.uid, main, processes,
            routes = WakeRoutes.choose(all, main, held), tie = WakeRoutes.tie(all, main, held),
        )
    }

    private fun doors(key: AppKey, info: PackageInfo): List<Door> {
        val widgets = widgetReceivers(key)
        val accounts = accountServices(key)
        val receivers = info.receivers.orEmpty().map {
            Door(
                Door.Kind.RECEIVER, it.name, exported = it.exported, enabled = it.enabled,
                permission = it.permission, process = it.processName,
                role = if (it.name in widgets) Door.Role.WIDGET else Door.Role.OTHER,
            )
        }
        val services = info.services.orEmpty().map {
            Door(
                Door.Kind.SERVICE, it.name, exported = it.exported, enabled = it.enabled,
                permission = it.permission, process = it.processName,
                role = if (it.name in accounts) Door.Role.ACCOUNT else Door.Role.OTHER,
            )
        }
        val providers = info.providers.orEmpty().map {
            Door(
                Door.Kind.PROVIDER, it.name, authority = it.authority.orEmpty().substringBefore(';'),
                exported = it.exported, enabled = it.enabled,
                // Either permission opens a provider; a reader is enough for us.
                permission = it.readPermission, process = it.processName,
            )
        }
        return receivers + services + providers
    }

    private fun widgetReceivers(key: AppKey): Set<String> = runCatching {
        AppWidgetManager.getInstance(context)
            .getInstalledProvidersForPackage(key.pkg, OtherUser.handle(key.userId))
            .map { it.provider.className }.toSet()
    }.getOrDefault(emptySet())

    private fun accountServices(key: AppKey): Set<String> = ACCOUNT_ACTIONS.flatMap { action ->
        runCatching {
            val intent = Intent(action).setPackage(key.pkg)
            val pm = context.packageManager
            if (key.userId == myUser) {
                pm.queryIntentServices(intent, 0)
            } else {
                @Suppress("UNCHECKED_CAST")
                pm.javaClass.getMethod(
                    "queryIntentServicesAsUser", Intent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                ).invoke(pm, intent, 0, key.userId) as List<ResolveInfo>
            }
        }.getOrDefault(emptyList())
    }.mapNotNullTo(HashSet()) { it.serviceInfo?.name }

    /**
     * Makes Android start the app's process. Returns false when the system refused at once; whether
     * the process really came up is for the caller to see.
     */
    fun nudge(key: AppKey, route: WakeRoute): Boolean = when (route.door.kind) {
        Door.Kind.PROVIDER -> askProvider(key, route.door.authority)
        Door.Kind.SERVICE -> touchService(key, route.door.className)
        Door.Kind.RECEIVER -> broadcast(key, route.door.className)
    }

    private fun askProvider(key: AppKey, authority: String): Boolean {
        // The call returns when the app is up, or not at all for a while.
        callers.execute {
            runCatching { Sys.startByProvider(authority, key.userId) }
                .onFailure { Log.i(Guard.TAG, "$key: the system did not ask $authority: $it") }
        }
        return true
    }

    private fun touchService(key: AppKey, service: String): Boolean {
        val brief = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(ACCOUNT_ACTIONS.first()).setComponent(ComponentName(key.pkg, service))
        val bound = runCatching { OtherUser.bindService(context, intent, brief, Context.BIND_AUTO_CREATE, key.userId) }
            .getOrDefault(false)
        // Keep the door open until the pin is in place, or Android may drop the process again.
        handler.postDelayed({ runCatching { context.unbindService(brief) } }, HOLD_MS)
        return bound
    }

    private fun broadcast(key: AppKey, receiver: String): Boolean = runCatching {
        val intent = Intent(WakeRoutes.MAINTENANCE[receiver] ?: ACTION_WAKE)
            .setComponent(ComponentName(key.pkg, receiver))
            // Reaches an app that was force-stopped, which also lifts its "stopped" mark: while
            // that mark is set, Android delivers no push messages to it.
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
        OtherUser.sendBroadcast(context, intent, key.userId)
        true
    }.getOrDefault(false)

    fun close() = callers.shutdownNow()

    private fun packageInfo(key: AppKey, flags: Int): PackageInfo? = runCatching {
        val pm = context.packageManager
        if (key.userId == myUser) {
            pm.getPackageInfo(key.pkg, flags)
        } else {
            pm.javaClass.getMethod(
                "getPackageInfoAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            ).invoke(pm, key.pkg, flags, key.userId) as PackageInfo?
        }
    }.getOrNull()

    private fun heldPermissions(): Set<String> = setOf(android.Manifest.permission.DUMP).filterTo(HashSet()) {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_WAKE = "com.essam.holdfast.WAKE"

        /** What the system itself uses to connect to account and sync services. */
        val ACCOUNT_ACTIONS = listOf("android.accounts.AccountAuthenticator", "android.content.SyncAdapter")
        private const val HOLD_MS = 15_000L
    }
}
