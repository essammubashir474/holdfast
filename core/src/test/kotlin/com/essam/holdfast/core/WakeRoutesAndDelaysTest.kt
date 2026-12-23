package com.essam.holdfast.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeRoutesTest {
    private val main = "com.example.chat"
    private val dump = "android.permission.DUMP"

    private fun receiver(
        name: String, permission: String? = null, exported: Boolean = true,
        process: String = main, widget: Boolean = false,
    ) = Door(
        Door.Kind.RECEIVER, name, exported = exported, permission = permission, process = process,
        role = if (widget) Door.Role.WIDGET else Door.Role.OTHER,
    )

    private fun service(name: String, role: Door.Role, permission: String? = null, exported: Boolean = true, process: String = main) =
        Door(Door.Kind.SERVICE, name, exported = exported, permission = permission, process = process, role = role)

    private fun provider(name: String, permission: String? = null, exported: Boolean = true, process: String = main) =
        Door(Door.Kind.PROVIDER, name, authority = "$name.auth", exported = exported, permission = permission, process = process)

    private val profile = receiver("androidx.profileinstaller.ProfileInstallReceiver", dump)
    private val diagnostics = receiver("androidx.work.impl.diagnostics.DiagnosticsReceiver", dump)

    private val startup = provider("androidx.startup.InitializationProvider", exported = false)
    private val firebase = provider("com.google.firebase.provider.FirebaseInitProvider", exported = false)

    @Test
    fun theSystemIsAskedFirst() {
        val account = service("AccountService", Door.Role.ACCOUNT)
        val routes = WakeRoutes.choose(
            listOf(receiver("Widget", widget = true), diagnostics, account, startup), main, setOf(dump),
        )
        assertEquals(
            listOf(
                WakeRoute.Reason.PROVIDER, WakeRoute.Reason.ACCOUNT_SERVICE,
                WakeRoute.Reason.MAINTENANCE_RECEIVER, WakeRoute.Reason.WIDGET_RECEIVER,
            ),
            routes.map { it.why },
        )
    }

    @Test
    fun aProviderMayBeClosedToOthers() {
        val guarded = provider("Guarded", permission = "com.example.SECRET", exported = false)
        assertEquals(listOf("Guarded"), WakeRoutes.choose(listOf(guarded), main, emptySet()).map { it.door.className })
    }

    @Test
    fun ofManyProvidersTheIdleOnesAreChosen() {
        val many = (1..5).map { provider("Data$it") }
        val routes = WakeRoutes.choose(many + firebase + startup, main, emptySet())
        assertEquals(listOf(startup, firebase), routes.map { it.door })
    }

    @Test
    fun aProviderInTheMainProcessBeatsAnIdleOneBeside() {
        val beside = startup.copy(process = "$main:remote")
        assertEquals("Data", WakeRoutes.choose(listOf(beside, provider("Data")), main, emptySet()).first().door.className)
    }

    @Test
    fun withoutDumpTheMaintenanceReceiversAreOutOfReach() {
        assertTrue(WakeRoutes.choose(listOf(profile, diagnostics), main, emptySet()).isEmpty())
        assertEquals(2, WakeRoutes.choose(listOf(profile, diagnostics), main, setOf(dump)).size)
    }

    @Test
    fun closedReceiversAndServicesAreNeverTried() {
        val routes = WakeRoutes.choose(
            listOf(
                service("Private", Door.Role.ACCOUNT, exported = false),
                service("Guarded", Door.Role.ACCOUNT, permission = "com.example.SECRET"),
                receiver("some.other.Receiver"), profile.copy(enabled = false), startup.copy(enabled = false),
            ),
            main, setOf(dump),
        )
        assertTrue(routes.isEmpty(), routes.toString())
    }

    @Test
    fun doorsIntoTheMainProcessArePreferred() {
        val push = provider("Push", process = "$main:push")
        val routes = WakeRoutes.choose(listOf(push, receiver("Widget", widget = true)), main, emptySet())
        assertEquals(listOf("Widget", "Push"), routes.map { it.door.className })
    }

    @Test
    fun aStandingConnectionGoesOnlyToAccountServicesOfTheMainProcess() {
        val account = service("AccountService", Door.Role.ACCOUNT)
        val doors = listOf(
            service("SomethingElse", Door.Role.OTHER),
            service("SideAccount", Door.Role.ACCOUNT, process = "$main:sync"),
            service("Private", Door.Role.ACCOUNT, exported = false),
            service("Guarded", Door.Role.ACCOUNT, permission = "com.example.SECRET"),
            account,
        )
        assertEquals(account, WakeRoutes.tie(doors, main, setOf(dump)))
        assertNull(WakeRoutes.tie(doors - account, main, setOf(dump)))
    }

    @Test
    fun otherServicesAreNeverUsedToWake() {
        val routes = WakeRoutes.choose(listOf(service("Player", Door.Role.OTHER)), main, setOf(dump))
        assertTrue(routes.isEmpty())
    }

    @Test
    fun disabledReceiversAreSkipped() {
        val routes = WakeRoutes.choose(listOf(profile.copy(enabled = false)), main, setOf(dump))
        assertTrue(routes.isEmpty())
    }
}

class DelaysTest {
    private val now = 1_800_000_000_000L

    @Test
    fun plainDelay() = assertEquals(4_000L, Delays.of(now - 4_000, now))

    @Test
    fun missingOrImpossibleTimesSayNothing() {
        assertNull(Delays.of(0, now))
        assertNull(Delays.of(now, now), "an app that stamps the moment of posting")
        assertNull(Delays.of(now - 40, now), "the same, on a slow phone")
        assertNull(Delays.of(now + 60_000, now), "a reminder for the future")
        assertNull(Delays.of(now - 3 * 24 * 60 * 60_000L, now), "an old item shown again")
    }

    @Test
    fun aSlightlyFastServerClockCountsAsNoDelay() = assertEquals(0L, Delays.of(now + 900, now))

    @Test
    fun summary() {
        val s = assertNotNull(Delays.summarise(listOf(500, 700, 900, 1_000, 120_000)))
        assertEquals(5, s.count)
        assertEquals(900, s.medianMs)
        assertEquals(120_000, s.worstMs)
        assertEquals(1, s.late)
        assertNull(Delays.summarise(emptyList()))
        assertEquals(500, Delays.summarise(listOf(500))?.p90Ms)
    }
}
