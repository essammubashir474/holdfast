package com.essam.holdfast.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.sys.Phone

/**
 * Phones whose maker decides on its own which apps may run. No permission reaches that switch, so
 * the owner has to be shown to it.
 */
class Maker(private val context: Context) {
    private val prefs = context.getSharedPreferences("maker", Context.MODE_PRIVATE)

    val isStrict: Boolean = Phone.isStrict || pretend

    /** Apps the owner says are taken out of the automatic management. */
    fun settled(): Set<String> = prefs.getStringSet("settled", null).orEmpty()

    fun settle(apps: Collection<String>) = prefs.edit().putStringSet("settled", settled() + apps).apply()

    fun openAppLaunch() = open(
        Intent("hihonor.intent.action.HSM_STARTUPAPP_MANAGER"),
        page("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        page("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
        Intent("huawei.intent.action.HSM_STARTUPAPP_MANAGER"),
        page("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )

    fun openBattery() = open(
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
        page("com.hihonor.systemmanager", "com.hihonor.systemmanager.power.ui.HwPowerManagerActivity"),
        Intent(Settings.ACTION_SETTINGS),
    )

    private fun page(pkg: String, activity: String) = Intent().setComponent(ComponentName(pkg, activity))

    /** Opens the first page that exists on this phone. */
    private fun open(vararg pages: Intent) {
        pages.firstOrNull { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    companion object {
        /** Lets a test build show these pages on any phone. */
        var pretend = false
            set(on) {
                field = on && BuildConfig.BUILD_TYPE != "release"
            }
    }
}
