package com.essam.holdfast.core

/** A component of another app, reduced to what matters for reaching it. */
data class Door(
    val kind: Kind,
    val className: String,
    /** Provider authority; empty for the other kinds. */
    val authority: String = "",
    val exported: Boolean,
    val enabled: Boolean = true,
    /** Permission a caller needs, or null. */
    val permission: String? = null,
    /** Name of the process it runs in. */
    val process: String,
    /** What the component is there for, as far as it matters here. */
    val role: Role = Role.OTHER,
) {
    enum class Kind { RECEIVER, PROVIDER, SERVICE }

    enum class Role {
        OTHER,

        /** A home-screen widget: its receiver ignores actions it does not know. */
        WIDGET,

        /** An account or sync service: made for others to connect to, idle until asked something. */
        ACCOUNT,
    }
}

/** A way to start an app's process without showing anything. */
data class WakeRoute(val door: Door, val why: Reason) {
    enum class Reason { PROVIDER, ACCOUNT_SERVICE, MAINTENANCE_RECEIVER, WIDGET_RECEIVER }
}

/**
 * Picks how to reach an app.
 *
 * Opening the app's screen would work too, but it would jump into the user's face. These routes
 * only make Android start the process; the app then does whatever it does at start-up, which is
 * what re-opens its connections and registers it for messages again.
 */
object WakeRoutes {
    private const val DUMP = "android.permission.DUMP"

    /**
     * Receivers from Android's own libraries, present in most apps and reachable only for holders
     * of DUMP, each with an action of its own that changes nothing: a benchmark without a name, and
     * a line in the log. (An app may insist on an action that the receiver declares.)
     */
    val MAINTENANCE = mapOf(
        "androidx.profileinstaller.ProfileInstallReceiver" to "androidx.profileinstaller.action.BENCHMARK_OPERATION",
        "androidx.work.impl.diagnostics.DiagnosticsReceiver" to "androidx.work.diagnostics.REQUEST_DIAGNOSTICS",
    )

    /** Providers that exist only to run something at start-up, and do nothing when asked. */
    private val IDLE_PROVIDERS = listOf(
        "androidx.startup.InitializationProvider",
        "com.google.firebase.provider.FirebaseInitProvider",
        "androidx.core.content.FileProvider",
    )

    /** One provider is as good as the next. A second one is tried in case the first is odd. */
    private const val MAX_PROVIDERS = 2

    /**
     * @param mainProcess name of the app's main process; routes into it are preferred, because
     *   that is where push messages are received in nearly every app
     * @param held permissions we hold ourselves
     */
    fun choose(doors: List<Door>, mainProcess: String, held: Set<String>): List<WakeRoute> {
        val routes = ArrayList<WakeRoute>()
        // First the way on which the system itself starts the app, at our request. It works for
        // providers that are closed to others too, and phones that forbid apps to start one
        // another do not forbid it to the system.
        doors.filter { it.kind == Door.Kind.PROVIDER && it.enabled && it.authority.isNotEmpty() }
            .sortedWith(
                compareByDescending<Door> { it.process == mainProcess }
                    .thenBy { IDLE_PROVIDERS.indexOf(it.className).let { i -> if (i < 0) IDLE_PROVIDERS.size else i } },
            )
            .take(MAX_PROVIDERS).forEach { routes += WakeRoute(it, WakeRoute.Reason.PROVIDER) }

        fun add(kind: Door.Kind, why: WakeRoute.Reason, fits: (Door) -> Boolean) = doors
            .filter { it.kind == kind && fits(it) && it.isOpen(held) }.forEach { routes += WakeRoute(it, why) }
        add(Door.Kind.SERVICE, WakeRoute.Reason.ACCOUNT_SERVICE) { it.role == Door.Role.ACCOUNT }
        if (DUMP in held) add(Door.Kind.RECEIVER, WakeRoute.Reason.MAINTENANCE_RECEIVER) { it.className in MAINTENANCE }
        add(Door.Kind.RECEIVER, WakeRoute.Reason.WIDGET_RECEIVER) { it.role == Door.Role.WIDGET }

        // Stable: keeps the order of kinds above, but puts the main process first.
        return routes.sortedByDescending { it.door.process == mainProcess }.distinctBy { it.door.className }
    }

    /**
     * The service to stay connected to, or null.
     *
     * A standing connection from a foreground service lifts the other app to the same level, so
     * that not even clearing the recent-apps list ends it. Only account and sync services qualify:
     * the system itself connects to them all the time, and a connection makes them do nothing.
     */
    fun tie(doors: List<Door>, mainProcess: String, held: Set<String>): Door? = doors
        .filter { it.kind == Door.Kind.SERVICE && it.role == Door.Role.ACCOUNT && it.isOpen(held) }
        // Holding a side process would leave the main one unprotected.
        .firstOrNull { it.process == mainProcess }

    private fun Door.isOpen(held: Set<String>) = exported && enabled && (permission == null || permission in held)
}
