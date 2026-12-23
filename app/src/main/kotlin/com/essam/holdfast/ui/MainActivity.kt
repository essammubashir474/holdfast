package com.essam.holdfast.ui

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.essam.holdfast.guard.AppKey
import com.essam.holdfast.guard.NotificationWatch
import com.essam.holdfast.setup.PairingService
import com.essam.holdfast.setup.SetupScript
import kotlinx.coroutines.delay

/** The screens. Going back from any of them leads to [Home]. */
sealed interface Place {
    data object Home : Place
    data object Choose : Place
    data object Setup : Place
    data object Settings : Place
    data object Honor : Place
    data object Others : Place
    data class App(val key: String) : Place

    companion object {
        val Saver = listSaver<Place, String>(
            save = { if (it is App) listOf("App", it.key) else listOf(it.toString()) },
            restore = {
                when (it[0]) {
                    "App" -> App(it[1])
                    "Choose" -> Choose
                    "Setup" -> Setup
                    "Settings" -> Settings
                    "Honor" -> Honor
                    "Others" -> Others
                    else -> Home
                }
            },
        )
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var link: GuardLink
    private lateinit var maker: Maker
    private var rights by mutableStateOf<Rights?>(null)

    /** Counts how often the owner was asked to show us the list of apps. */
    private var asked by mutableIntStateOf(0)

    /** The switch for notification access was shown already, and access is still missing. */
    private var listenerTried = false

    /** The owner does not want notifications from us, although the setup needs one. */
    private var refused by mutableStateOf(false)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        refreshRights()
        if (allowed && rights?.canNotify == true) startPairing(known = false) else refused = true
    }
    private val askApps = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        asked++
        // Refused before, the phone does not ask again. Its page for Holdfast has the switch.
        if (!allowed) runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        link = GuardLink(applicationContext)
        rights = Rights.read(this)
        val catalog = Catalog(applicationContext)
        Maker.pretend = intent.getBooleanExtra("strict", false)
        maker = Maker(applicationContext)
        SetupScript.write(this)

        setContent {
            HoldfastTheme {
                val snapshot by link.snapshot.collectAsStateWithLifecycle()
                var place by rememberSaveable(stateSaver = Place.Saver) { mutableStateOf<Place>(Place.Home) }
                val home = { place = Place.Home }
                BackHandler(enabled = place != Place.Home) { home() }

                // The setup happens on a computer, so the only way to notice it is to look.
                LaunchedEffect(place, rights?.complete) {
                    while (place == Place.Setup && rights?.complete == false) {
                        delay(1_000)
                        refreshRights()
                    }
                }

                val r = rights ?: return@HoldfastTheme
                val apps = snapshot?.guard?.apps.orEmpty()
                // Kept here, so that coming back from an app finds the list where it was left.
                val homeList = rememberLazyListState()
                when (val at = place) {
                    Place.Home -> Home(
                        snapshot, r, catalog, maker, homeList,
                        onListener = {
                            // Android 13 and 14 may lock this switch for an app whose update came
                            // as a file. If it did not help the first time, the setup does.
                            if (listenerTried && Build.VERSION.SDK_INT in 33..34) place = Place.Setup else openListenerSettings()
                            listenerTried = true
                        },
                    ) { place = it }
                    Place.Setup -> SetupPage(
                        r, apps.filter { it.installed && !it.exempt }.map { it.key }, catalog, refused, ::startPairing, home,
                    )
                    Place.Settings -> SettingsPage(r, snapshot?.guard, link, maker, { place = it }, home)
                    Place.Honor -> HonorPage(apps.map { it.key }, catalog, maker, onDone = home, onBack = home)
                    Place.Others -> snapshot?.let { OthersPage(it, catalog, link::setReach, ::open, home) }
                    Place.Choose -> if (snapshot != null) Choose(
                        apps.map { it.key }.toSet(), catalog, asked, onAsk = { askApps.launch(APP_LIST) },
                        onKeep = { link.keep(it) }, onDrop = { link.drop(it) }, onBack = home,
                    )
                    is Place.App -> {
                        val seen = snapshot
                        val app = seen?.guard?.apps?.firstOrNull { it.key == at.key }
                        when {
                            seen == null -> Unit
                            app == null -> LaunchedEffect(at) { home() }
                            else -> AppPage(
                                app, seen, catalog, r.canWork,
                                onGrip = { link.keep(app.key, it) },
                                onOpen = { open(app.key) },
                                onDrop = { link.drop(app.key); home() },
                                onBack = home,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        link.connect()
    }

    override fun onResume() {
        super.onResume()
        refreshRights()
    }

    override fun onStop() {
        // Without a card in the recent-apps screen there is nothing to swipe away by accident, and
        // one reason less for "close all" to reach Holdfast. While there is something left to do in
        // the phone's settings, the card is the way back.
        val apps = link.snapshot.value?.guard?.apps.orEmpty()
        val settled = rights?.complete == true && apps.isNotEmpty() && apps.all { it.exempt || !it.installed } &&
            (!maker.isStrict || apps.all { it.key in maker.settled() })
        getSystemService(ActivityManager::class.java).appTasks.forEach { it.setExcludeFromRecents(settled) }
        link.disconnect()
        super.onStop()
    }

    private fun refreshRights() {
        val now = Rights.read(this)
        if (now.listen) listenerTried = false
        if (now != rights) {
            rights = now
            // The guard has to try again with what it was just given.
            link.lookNow()
        }
    }

    private fun startPairing(known: Boolean) {
        // A phone that still knows us needs no code. If it turns out that it does not, the page says so.
        if (!known && rights?.canNotify != true) {
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) else refused = true
            return
        }
        PairingService.start(this)
        if (!known) openDeveloperOptions(this)
    }

    /** One switch in the phone's settings gives notification access back. No setup needed. */
    private fun openListenerSettings() {
        val me = ComponentName(this, NotificationWatch::class.java).flattenToString()
        val page = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me)
        runCatching { startActivity(page) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
    }

    private fun open(key: String) {
        val app = AppKey.parse(key)
        val launcher = getSystemService(LauncherApps::class.java)
        val user: UserHandle = launcher.profiles.firstOrNull { it.hashCode() == app.userId } ?: Process.myUserHandle()
        runCatching {
            val activity = launcher.getActivityList(app.pkg, user).first().componentName
            launcher.startMainActivity(activity, user, null, null)
        }
    }

    private companion object {
        /** Chinese ROMs hide the list of apps behind this. */
        const val APP_LIST = "com.android.permission.GET_INSTALLED_APPS"
    }
}
